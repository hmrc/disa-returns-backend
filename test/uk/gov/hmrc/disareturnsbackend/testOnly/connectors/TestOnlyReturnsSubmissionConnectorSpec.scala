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

package uk.gov.hmrc.disareturnsbackend.testOnly.connectors

import base.SpecBase
import com.github.tomakehurst.wiremock.client.WireMock.*
import org.scalatest.BeforeAndAfterEach
import play.api.Application
import play.api.http.Status.*
import play.api.libs.json.{JsNull, JsObject, Json}
import uk.gov.hmrc.disareturnsbackend.testOnly.models.*
import uk.gov.hmrc.http.{HeaderCarrier, UpstreamErrorResponse}
import uk.gov.hmrc.http.test.WireMockSupport

import java.time.{Instant, LocalDate}

class TestOnlyReturnsSubmissionConnectorSpec extends SpecBase with WireMockSupport with BeforeAndAfterEach {
  override lazy val app: Application = applicationBuilder()
    .configure(
      "microservice.services.disa-returns-submission.protocol" -> "http",
      "microservice.services.disa-returns-submission.host"     -> "localhost",
      "microservice.services.disa-returns-submission.port"     -> wireMockPort
    )
    .build()

  private val connector                  = inject[TestOnlyReturnsSubmissionConnector]
  private implicit val hc: HeaderCarrier = HeaderCarrier()
  private val getPath                    = s"/disa-returns-submission/test-only/overrides/$testZReference"

  private def stubGetOverrides(body: JsObject): Unit =
    stubFor(
      get(getPath).willReturn(
        aResponse()
          .withStatus(OK)
          .withHeader("Content-Type", "application/json")
          .withBody(body.toString())
      )
    )

  "TestOnlyReturnsSubmissionConnector.getOverrides" - {
    "must read the clock and reporting-window overrides" in {
      stubGetOverrides(
        Json.obj(
          "zReference"      -> testZReference,
          "clock"           -> Json.obj("date" -> "2026-06-20"),
          "reportingWindow" -> Json.obj(
            "startDate" -> "2026-06-19T23:59:00Z",
            "endDate"   -> "2026-06-20T00:01:00Z"
          )
        )
      )

      connector.getOverrides(testZReference).futureValue mustBe TestOverride(
        testZReference,
        Some(ClockOverride(LocalDate.parse("2026-06-20"))),
        Some(
          ReportingWindowOverride(Instant.parse("2026-06-19T23:59:00Z"), Instant.parse("2026-06-20T00:01:00Z"))
        )
      )
    }

    "must read null overrides as absent" in {
      stubGetOverrides(Json.obj("zReference" -> testZReference, "clock" -> JsNull, "reportingWindow" -> JsNull))

      connector.getOverrides(testZReference).futureValue mustBe TestOverride(testZReference, None, None)
    }

    "must fail for an unexpected submission response" in {
      stubFor(get(getPath).willReturn(aResponse().withStatus(BAD_GATEWAY)))

      connector.getOverrides(testZReference).failed.futureValue mustBe a[UpstreamErrorResponse]
    }
  }
}
