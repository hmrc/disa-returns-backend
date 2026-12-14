/*
 * Copyright 2025 HM Revenue & Customs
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

package uk.gov.hmrc.disareturnsbackend

import config.*
import play.api.{Configuration, Environment}
import play.api.inject.{Binding, Module as AppModule, bind as binding}
import uk.gov.hmrc.disareturnsbackend.converters.*
import uk.gov.hmrc.disareturnsbackend.controllers.actions.*
import uk.gov.hmrc.disareturnsbackend.jobs.{MonthlyReturnSubmissionWorkItemJob, MonthlyReturnWorkItemJob}
import uk.gov.hmrc.disareturnsbackend.mappers.{UpscanCallbackMapper, UpscanCallbackMapperImpl}
import uk.gov.hmrc.disareturnsbackend.services.*
import uk.gov.hmrc.disareturnsbackend.testOnly.TestOnlySubmissionTimeSource
import uk.gov.hmrc.disareturnsbackend.utils.{SystemClock, TimeSource}
import uk.gov.hmrc.disareturnsbackend.validators.{RegexZReferenceValidator, ZReferenceValidator}

import java.time.{Clock, ZoneOffset}

class Module extends AppModule:

  override def bindings(
    environment: Environment,
    configuration: Configuration
  ): Seq[Binding[_]] = {

    val authTokenInitialiserBindings: Seq[Binding[?]] =
      if (configuration.get[Boolean]("create-internal-auth-token-on-start")) {
        Seq(
          binding[InternalAuthTokenInitialiser]
            .to[InternalAuthTokenInitialiserImpl]
        )
      } else {
        Seq(
          binding[InternalAuthTokenInitialiser]
            .to[NoOpInternalAuthTokenInitialiser]
        )
      }

    val timeSourceBindings: Seq[Binding[?]] =
      if (configuration.getOptional[String]("application.router").contains("testOnlyDoNotUseInAppConf.Routes")) {
        Seq(
          binding[TimeSource].to[TestOnlySubmissionTimeSource]
        )
      } else {
        Seq(
          binding[TimeSource].to[SystemClock]
        )
      }

    Seq(
      binding[RequestAuthAndValidationAction].to[RequestAuthAndValidationActionImpl],
      binding[RequestAuthAction].to[RequestAuthAndValidationActionImpl],
      binding[ZReferenceValidator].to[RegexZReferenceValidator],
      binding[MonthlyReturnWorkItemJob].toSelf,
      binding[MonthlyReturnSubmissionWorkItemJob].toSelf,
      binding[MonthlyReturnCsvConverter].to[MonthlyReturnCsvConverterImpl],
      binding[MonthlyReturnXlsxConverter].to[MonthlyReturnXlsxConverterImpl],
      binding[MonthlyReturnNdjsonWriter].to[MonthlyReturnNdjsonWriterImpl],
      binding[MonthlyReturnFileUploadProcessingService].to[MonthlyReturnFileUploadProcessingServiceImpl],
      binding[MonthlyReturnAuditService].toSelf,
      binding[UpscanCallbackMapper].to[UpscanCallbackMapperImpl],
      binding[Clock].to(Clock.systemDefaultZone.withZone(ZoneOffset.UTC)),
      binding[AppInitialiser].toSelf.eagerly()
    ) ++ timeSourceBindings ++ authTokenInitialiserBindings
  }
