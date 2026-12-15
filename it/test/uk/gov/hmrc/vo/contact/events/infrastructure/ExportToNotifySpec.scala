/*
 * Copyright 2026 HM Revenue & Customs
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package uk.gov.hmrc.vo.contact.events.infrastructure

import jakarta.inject.{Inject, Singleton}
import org.apache.pekko.actor.ActorSystem
import org.apache.pekko.testkit.TestProbe
import play.api.inject.bind
import play.api.inject.guice.GuiceApplicationBuilder
import play.api.{Application, Configuration, Logging}
import uk.gov.hmrc.http.HeaderCarrier
import uk.gov.hmrc.mongo.MongoComponent
import uk.gov.hmrc.mongo.lock.{LockService, MongoLockRepository}
import uk.gov.hmrc.vo.contact.events.connectors.NotifyConnector
import uk.gov.hmrc.vo.contact.events.models.{QueuedDataTransfer, VODataTransfer}
import uk.gov.hmrc.vo.contact.events.repository.QueuedDataTransferRepository
import uk.gov.hmrc.vo.contact.events.util.LightweightITFixture.aQueuedDataTransfer
import uk.gov.hmrc.vo.service.connectors.AuditService
import uk.gov.hmrc.vo.unit.test.db.MongoDBAppSpec
import uk.gov.service.notify.SendEmailResponse

import java.time.Clock
import java.util.concurrent.TimeUnit
import scala.concurrent.duration.*
import scala.concurrent.{ExecutionContext, Future, Promise}
import scala.language.postfixOps
import scala.util.{Failure, Success, Try}

class ExportToNotifySpec extends MongoDBAppSpec[QueuedDataTransfer, QueuedDataTransferRepository]:

  override def fakeApplication(): Application =
    new GuiceApplicationBuilder()
      .configure(
        Map(
          "voaExport.enable" -> false
        )
      )
      .overrides(
        bind[MongoComponent].toInstance(mongoComponent),
        bind[Clock].toInstance(Clock.systemUTC),
        bind[NotifyConnector].to[TestNotifyConnector]
      )
      .build()

  private val testNotifyConnector: TestNotifyConnector = inject[TestNotifyConnector]

  private val dummySuccessfulResponse =
    Success(
      SendEmailResponse(
        """{
          |  "id": "740e5834-3a29-46b4-9a6f-16142fde533a",
          |  "content": {
          |    "subject": "SUBJECT TEXT",
          |    "body": "MESSAGE TEXT",
          |  },
          |  "template": {
          |    "id": "f33517ff-2a88-4f6e-b855-c550268ce08a",
          |    "version": 1,
          |    "uri": "https://api.notifications.service.gov.uk/v2/template/f33517ff-2a88-4f6e-b855-c550268ce08a"
          |  }
          |}""".stripMargin
      )
    )

  "Scheduler" should {
    "Schedule event and export data to VO" in {
      testNotifyConnector.transfer = List.empty[VODataTransfer]
      testNotifyConnector.response = dummySuccessfulResponse

      implicit val actorSystem: ActorSystem = app.actorSystem

      val probe = TestProbe("test-probe")
      actorSystem.eventStream.subscribe(probe.ref, classOf[ExportEvent]) // subscribe for event

      val transfer = aQueuedDataTransfer()
      mongoRepository.insert(transfer).futureValue // item is in database, can trigger scheduler

      val scheduler = createScheduler()
      scheduler.start()

      val exportEvent = probe.expectMsgType[ExportEvent](3 seconds)

      val queueSize = mongoRepository.count.futureValue

      exportEvent shouldBe ExportSuccess
      queueSize   shouldBe Some(0)

      testNotifyConnector.transfer.head shouldBe transfer.voDataTransfer
    }

    "Keep items in DB if export fail" in {
      testNotifyConnector.transfer = List.empty[VODataTransfer]
      testNotifyConnector.response = Failure(RuntimeException("Send email failure"))

      implicit val actorSystem: ActorSystem = app.actorSystem

      val probe = TestProbe("test-probe")
      actorSystem.eventStream.subscribe(probe.ref, classOf[ExportEvent]) // subscribe for event

      val transfer = aQueuedDataTransfer()
      mongoRepository.insert(transfer).futureValue // item is in database, can trigger scheduler

      val scheduler = createScheduler()
      scheduler.start()

      val exportEvent = probe.expectMsgType[ExportEvent](3 seconds)

      val queueSize = mongoRepository.count.futureValue

      exportEvent shouldBe ExportSuccess
      queueSize   shouldBe Some(1)
    }

    "recover from a failed job and schedule the next run" in {
      implicit val actorSystem: ActorSystem = app.actorSystem

      val runInvoked  = Promise[Unit]()
      val rescheduled = Promise[Unit]()

      val scheduler = FailedJobScheduler(
        actorSystem,
        inject[MongoLockRepository],
        runInvoked,
        rescheduled
      )

      scheduler.start()

      runInvoked.future.futureValue
      rescheduled.future.futureValue
    }
  }

  def createScheduler(): VODataTransferScheduler =
    val actorSystem                              = inject[ActorSystem]
    val mongoLockRepository: MongoLockRepository = inject[MongoLockRepository]

    VODataTransferScheduler(
      actorSystem.scheduler,
      actorSystem.eventStream,
      ScheduleEvery1Second(),
      inject[VODataTransferExporter],
      mongoLockRepository
    )

  class ScheduleEvery1Second extends DefaultRegularSchedule:
    override def timeUntilNextRun(): FiniteDuration = FiniteDuration.apply(1, TimeUnit.SECONDS)

  private class FailedJobScheduler(
    actorSystem: ActorSystem,
    mongoLockRepository: MongoLockRepository,
    runInvoked: Promise[Unit],
    rescheduled: Promise[Unit]
  ) extends LockedJobScheduler[ExportEvent](actorSystem.scheduler, actorSystem.eventStream)
    with Logging:

    override val name: String = "FailedJobScheduler"

    override val schedule: Schedule = new Schedule:
      private var calls = 0

      override def timeUntilNextRun(): FiniteDuration = synchronized {
        calls += 1
        if calls == 2 then rescheduled.trySuccess(())
        if calls == 1 then 1.millis else 1.day
      }

    override protected val lockService: LockService =
      LockService(mongoLockRepository, s"failed-${java.util.UUID.randomUUID()}", 1.hour)

    override def runJob()(using ec: ExecutionContext): Future[ExportEvent] =
      runInvoked.trySuccess(())
      Future.failed(RuntimeException("Job failed"))

@Singleton
class TestNotifyConnector @Inject() (
  config: Configuration,
  auditService: AuditService
) extends NotifyConnector(config, auditService):

  var transfer: List[VODataTransfer]   = List[VODataTransfer]()
  var response: Try[SendEmailResponse] = Failure(RuntimeException("Send email failure"))

  override def sendEmailToVO(dataTransfer: VODataTransfer)(using hc: HeaderCarrier): Try[SendEmailResponse] =
    println("dataTransfer: " + dataTransfer)
    transfer = dataTransfer :: transfer
    response
