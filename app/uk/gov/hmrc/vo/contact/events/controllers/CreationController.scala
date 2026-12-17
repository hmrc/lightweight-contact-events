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

package uk.gov.hmrc.vo.contact.events.controllers

import jakarta.inject.{Inject, Singleton}
import play.api.Logger
import play.api.libs.json.*
import play.api.mvc.{Action, AnyContent, ControllerComponents, DefaultActionBuilder}
import uk.gov.hmrc.play.bootstrap.backend.controller.BackendController
import uk.gov.hmrc.vo.contact.events.config.AppConfig
import uk.gov.hmrc.vo.contact.events.models.{Contact, QueuedDataTransfer, VODataTransfer}
import uk.gov.hmrc.vo.contact.events.repository.QueuedDataTransferRepository

import scala.concurrent.{ExecutionContext, Future}

@Singleton
class CreationController @Inject() (
  val queueRepository: QueuedDataTransferRepository,
  val appConfig: AppConfig,
  val action: DefaultActionBuilder,
  override val controllerComponents: ControllerComponents
)(using ec: ExecutionContext
) extends BackendController(controllerComponents):

  def create: Action[AnyContent] = action.async { implicit request =>
    createContact(request.body.asJson) match
      case Right(contact) =>
        val jsonData = VODataTransfer(contact, appConfig)
        val result   = queueRepository.insert(QueuedDataTransfer(jsonData))

        result.map(_ => Ok)
          .recover {
            case ex: Exception =>
              Logger(getClass).warn("Unable to store email to mongo Queue", ex)
              InternalServerError(s"Unable to store email to mongo Queue: ${ex.getMessage}")
          }
      case Left(error)    =>
        Logger(getClass).warn(error)
        Future.successful(BadRequest(error))
  }

  private[controllers] def createContact(json: Option[JsValue]): Either[String, Contact] =
    json match
      case Some(value) =>
        val model = Json.fromJson[Contact](value)
        model match
          case JsSuccess(contact, _) => Right(contact)
          case JsError(_)            => Left("Unable to parse " + value)
      case None        => Left("No Json available")
