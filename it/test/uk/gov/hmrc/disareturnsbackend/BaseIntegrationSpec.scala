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

package uk.gov.hmrc.disareturnsbackend

import base.TestConstants
import com.github.tomakehurst.wiremock.client.WireMock.*
import org.scalatest.concurrent.*
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec
import org.scalatest.*
import org.scalatestplus.play.guice.GuiceOneServerPerSuite
import org.mongodb.scala.ObservableFuture
import org.mongodb.scala.model.Filters
import play.api.Application
import play.api.http.HeaderNames.*
import play.api.http.Status.*
import play.api.inject.bind
import play.api.inject.guice.GuiceApplicationBuilder
import play.api.libs.json.*
import play.api.libs.ws.WSClient
import play.api.test.DefaultAwaitTimeout
import play.api.test.Helpers.await
import uk.gov.hmrc.disareturnsbackend.utils.Constants.{AGENT_ENROLMENT_KEY, DISA_ENROLMENT_KEY, Z_REFERENCE_IDENTIFIER_KEY}
import uk.gov.hmrc.disareturnsbackend.utils.RequestUtils
import uk.gov.hmrc.http.test.WireMockSupport
import uk.gov.hmrc.mongo.MongoComponent
import uk.gov.hmrc.play.audit.http.connector.DatastreamMetrics

import java.time.*
import scala.concurrent.ExecutionContext
import scala.reflect.ClassTag

trait BaseIntegrationSpec
    extends AnyWordSpec
    with Matchers
    with GuiceOneServerPerSuite
    with BeforeAndAfterEach
    with BeforeAndAfterAll
    with DefaultAwaitTimeout
    with ScalaFutures
    with IntegrationPatience
    with WireMockSupport
    with TestConstants
    with RequestUtils {

  protected val integrationTestNow: Instant = Instant.parse("2026-06-17T12:00:00Z")

  override lazy val app: Application = new GuiceApplicationBuilder()
    .configure(config)
    .overrides(
      bind[Clock].toInstance(Clock.fixed(integrationTestNow, ZoneOffset.UTC)),
      bind[DatastreamMetrics].toInstance(DatastreamMetrics.disabled)
    )
    .build()

  def config: Map[String, Any] =
    Map(
      "auditing.enabled"                                       -> false,
      "create-internal-auth-token-on-start"                    -> false,
      "mongodb.uri"                                            -> "mongodb://localhost:27017/disa-returns-backend-it",
      // Make ttl dynamic to account for mongo ttl monitor using wall clock
      "mongodb.monthlyReturnTimeToLiveInDays"                  -> math.max(
        20L,
        Duration.between(integrationTestNow, Instant.now()).toDays + 20L
      ),
      "microservice.services.auth.protocol"                    -> "http",
      "microservice.services.auth.host"                        -> "localhost",
      "microservice.services.auth.port"                        -> wireMockPort,
      "microservice.services.disa-returns-submission.protocol" -> "http",
      "microservice.services.disa-returns-submission.host"     -> "localhost",
      "microservice.services.disa-returns-submission.port"     -> wireMockPort,
      "microservice.services.disa-account.protocol"            -> "http",
      "microservice.services.disa-account.host"                -> "localhost",
      "microservice.services.disa-account.port"                -> wireMockPort
    )

  protected def inject[T: ClassTag]: T =
    app.injector.instanceOf[T]

  implicit val ws: WSClient                       = inject[WSClient]
  implicit val executionContext: ExecutionContext = inject[ExecutionContext]

  override protected def defaultAuthorizationHeader: Option[String] = Some(testBearerToken)

  override protected def beforeEach(): Unit = {
    super.beforeEach()
    stubAuth()
    stubReturnsSubmissionReportingStatus()
    stubReturnsSubmissionCreateMonthlyReturn()
    stubReturnsSubmissionDeclareMonthlyReturn()
    stubReturnsSubmissionTestOnlyOverrides()
    clearMongoCollections()
  }

  protected def stubReturnsSubmissionTestOnlyOverrides(
    date: String = "2026-06-17",
    overridden: Boolean = false
  ): Unit = {
    val response = Json.obj(
      "zReference"      -> testZReference,
      "clock"           -> Option.when(overridden)(Json.obj("date" -> date)),
      "reportingWindow" -> None
    )
    stubFor(
      com.github.tomakehurst.wiremock.client.WireMock
        .get(urlPathMatching("/disa-returns-submission/test-only/overrides/[^/]+"))
        .willReturn(
          aResponse().withStatus(OK).withHeader("Content-Type", "application/json").withBody(response.toString())
        )
    )
    stubFor(
      put(urlEqualTo("/disa-returns-submission/test-only/overrides"))
        .willReturn(aResponse().withStatus(NO_CONTENT))
    )
    stubFor(
      post(urlEqualTo("/disa-returns-submission/test-only/overrides/delete"))
        .willReturn(aResponse().withStatus(NO_CONTENT))
    )
  }

  protected def stubReturnsSubmissionCreateMonthlyReturn(
    status: Int = CREATED,
    submissionId: String = testSubmissionId.toString
  ): Unit =
    stubFor(
      post(urlPathMatching("/disa-returns-submission/monthly/[^/]+/[^/]+/[^/]+"))
        .willReturn(
          aResponse()
            .withStatus(status)
            .withHeader("Content-Type", "application/json")
            .withBody(Json.obj(submissionIdFieldName -> submissionId).toString())
        )
    )

  protected def stubReturnsSubmissionReportingStatus(open: Boolean = true, status: Int = OK): Unit =
    stubFor(
      com.github.tomakehurst.wiremock.client.WireMock
        .get(
          urlPathMatching("/disa-returns-submission/monthly/[^/]+/reporting-status")
        )
        .willReturn(
          aResponse()
            .withStatus(status)
            .withHeader("Content-Type", "application/json")
            .withBody(
              Json
                .obj(
                  "reportingWindowOpen"   -> open,
                  "reportingWindowStart"  -> "2026-06-06T00:00:00Z",
                  "reportingWindowEnd"    -> "2026-06-19T23:59:59Z",
                  "resolvedAt"            -> "2026-06-12T00:00:00Z",
                  "taxYear"               -> testTaxYear,
                  "month"                 -> testMonth,
                  "obligationClosed"      -> false,
                  "monthlyReturnDeclared" -> false
                )
                .toString()
            )
        )
    )

  protected def stubReturnsSubmissionGetMonthlyReturn(body: JsObject): Unit =
    stubFor(
      com.github.tomakehurst.wiremock.client.WireMock
        .get(
          urlPathMatching("/disa-returns-submission/monthly/[^/]+/[^/]+/[^/]+")
        )
        .willReturn(
          aResponse()
            .withStatus(OK)
            .withHeader("Content-Type", "application/json")
            .withBody(body.toString())
        )
    )

  protected def stubReturnsSubmissionDeclareMonthlyReturn(status: Int = OK, body: JsObject = Json.obj()): Unit =
    stubFor(
      post(urlPathMatching("/disa-returns-submission/monthly/[^/]+/[^/]+/[^/]+/declarations"))
        .willReturn(
          aResponse()
            .withStatus(status)
            .withHeader("Content-Type", "application/json")
            .withBody(body.toString())
        )
    )

  protected def stubAuth(
    zReference: String = testZReference,
    authorizationHeader: String = testBearerToken,
    state: String = "Activated",
    affinityGroup: String = "Organisation",
    includeDisaEnrolment: Boolean = true,
    includeAgentEnrolment: Boolean = false,
    agentEnrolmentState: String = "Activated"
  ): Unit = {
    val disaEnrolments  = if (includeDisaEnrolment) {
      Json.arr(
        Json.obj(
          "key"         -> DISA_ENROLMENT_KEY,
          "identifiers" -> Json.arr(Json.obj("key" -> Z_REFERENCE_IDENTIFIER_KEY, "value" -> zReference)),
          "state"       -> state
        )
      )
    } else Json.arr()
    val agentEnrolments = if (includeAgentEnrolment) {
      Json.arr(Json.obj("key" -> AGENT_ENROLMENT_KEY, "identifiers" -> Json.arr(), "state" -> agentEnrolmentState))
    } else Json.arr()

    stubFor(
      post(urlEqualTo("/auth/authorise"))
        .withHeader(AUTHORIZATION, equalTo(authorizationHeader))
        .willReturn(
          aResponse()
            .withStatus(OK)
            .withHeader("Content-Type", "application/json")
            .withBody(
              Json
                .obj("affinityGroup" -> affinityGroup, "allEnrolments" -> (disaEnrolments ++ agentEnrolments))
                .toString()
            )
        )
    )
  }

  protected def stubInvalidBearerToken(): Unit =
    stubFor(
      post(urlEqualTo("/auth/authorise"))
        .withHeader(AUTHORIZATION, equalTo(invalidTestBearerToken))
        .willReturn(
          aResponse()
            .withStatus(UNAUTHORIZED)
            .withHeader(WWW_AUTHENTICATE, """MDTP detail="InvalidBearerToken"""")
        )
    )

  def serviceUrl(path: String): String = s"http://localhost:$port$path"

  protected val nilReturnFalseRequest: JsObject = Json.obj(nilReturnFieldName -> false)

  def clearMongoCollections(): Unit = {
    val database = inject[MongoComponent].database

    Seq(
      monthlyReturnsCollectionName,
      monthlyReturnFileUploadWorkItemsCollectionName,
      monthlyReturnSubmissionWorkItemsCollectionName
    ).foreach { collectionName =>
      await(
        database
          .getCollection(collectionName)
          .deleteMany(Filters.empty())
          .toFuture()
      )
    }
  }
}
