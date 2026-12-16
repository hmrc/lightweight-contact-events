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

package uk.gov.hmrc.vo.contact.events

import jakarta.inject.Singleton
import play.api.inject.*
import play.api.{Configuration, Environment, Logging}
import uk.gov.hmrc.vo.contact.events.infrastructure.VODataTransferScheduler

import java.time.Clock

class SchedulerModule extends Module with Logging:

  override def bindings(environment: Environment, configuration: Configuration): Seq[Binding[?]] =
    if configuration.getOptional[String]("voaExport.enable").exists(_.toBoolean) then
      Seq(
        bind[VODataTransferScheduler].toSelf.eagerly(),
        bind[Clock].toInstance(Clock.systemUTC()).in[Singleton]
      )
    else
      logger.warn("Export disabled, transfers won't be exported to VO")
      Seq.empty
