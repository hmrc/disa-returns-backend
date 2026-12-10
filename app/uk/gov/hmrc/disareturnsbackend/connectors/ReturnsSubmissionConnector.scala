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

package uk.gov.hmrc.disareturnsbackend.connectors

import org.apache.pekko.stream.scaladsl.Source
import org.apache.pekko.util.ByteString
import play.api.http.Status.*
import play.api.libs.json.*
import play.api.libs.ws.*
import uk.gov.hmrc.disareturnsbackend.config.AppConfig
import uk.gov.hmrc.disareturnsbackend.connectors.ReturnsSubmissionConnector.*
import uk.gov.hmrc.disareturnsbackend.connectors.ReturnsSubmissionConnector.CreateMonthlyReturnSubmissionResult.*
import uk.gov.hmrc.disareturnsbackend.connectors.ReturnsSubmissionConnector.DeclareMonthlyReturnSubmissionResult.*
import uk.gov.hmrc.disareturnsbackend.models.{CreateMonthlyReturnResponse, ReportingStatus}
import uk.gov.hmrc.http.HttpReads.Implicits.readRaw
import uk.gov.hmrc.http.client.HttpClientV2
import uk.gov.hmrc.http.*

import java.util.UUID
import javax.inject.{Inject, Singleton}
import scala.concurrent.{ExecutionContext, Future}
import scala.util.Try

@Singleton
class ReturnsSubmissionConnector @Inject() (
  httpClient: HttpClientV2,
  appConfig: AppConfig
) {

  private implicit val ndjsonBodyWritable: BodyWritable[Source[ByteString, ?]] =
    BodyWritable(SourceBody(_), "application/x-ndjson")

  def getReportingStatus(
    zReference: String
  )(implicit hc: HeaderCarrier, ec: ExecutionContext): Future[ReportingStatus] =
    httpClient
      .get(url"${appConfig.returnsSubmissionService}/disa-returns-submission/monthly/$zReference/reporting-status")
      .setHeader(authorizationHeader)
      .execute
      .flatMap { response =>
        response.status match {
          case OK     => Future.successful(response.json.as[ReportingStatus])
          case status => Future.failed(UpstreamErrorResponse(response.body, status))
        }
      }

  def createMonthlyReturn(
    zReference: String,
    taxYear: String,
    month: Int,
    nilReturn: Boolean
  )(implicit hc: HeaderCarrier, ec: ExecutionContext): Future[CreateMonthlyReturnSubmissionResult] =
    httpClient
      .post(url"${appConfig.returnsSubmissionService}/disa-returns-submission/monthly/$zReference/$taxYear/$month")
      .setHeader(authorizationHeader)
      .withBody(Json.obj("nilReturn" -> nilReturn))
      .execute
      .flatMap { response =>
        response.status match {
          case CREATED              => Future.successful(Created(readSubmissionId(response.json.as[CreateMonthlyReturnResponse])))
          case CONFLICT             =>
            Future.successful(AlreadyExists(readSubmissionId(response.json.as[CreateMonthlyReturnResponse])))
          case UNPROCESSABLE_ENTITY =>
            Future.successful(CreateMonthlyReturnSubmissionResult.OutsideDeclarationPeriod)
          case status               => Future.failed(UpstreamErrorResponse(response.body, status))
        }
      }

  def getMonthlyReturn(
    zReference: String,
    taxYear: String,
    month: Int
  )(implicit hc: HeaderCarrier, ec: ExecutionContext): Future[Option[JsValue]] =
    httpClient
      .get(url"${appConfig.returnsSubmissionService}/disa-returns-submission/monthly/$zReference/$taxYear/$month")
      .setHeader(authorizationHeader)
      .execute
      .flatMap { response =>
        response.status match {
          case OK        => Future.successful(Some(response.json))
          case NOT_FOUND => Future.successful(None)
          case status    => Future.failed(UpstreamErrorResponse(response.body, status))
        }
      }

  def declareMonthlyReturn(
    zReference: String,
    taxYear: String,
    month: Int,
    nilReturn: Boolean,
    pendingSubmissionIds: List[String] = Nil
  )(implicit hc: HeaderCarrier, ec: ExecutionContext): Future[DeclareMonthlyReturnSubmissionResult] =
    httpClient
      .post(
        url"${appConfig.returnsSubmissionService}/disa-returns-submission/monthly/$zReference/$taxYear/$month/declarations"
      )
      .setHeader(authorizationHeader)
      .withBody(Json.obj("nilReturn" -> nilReturn, "pendingSubmissionIds" -> pendingSubmissionIds))
      .execute
      .flatMap { response =>
        response.status match {
          case OK                   => Future.successful(Declared)
          case NOT_FOUND            => Future.successful(MonthlyReturnNotFound)
          case UNPROCESSABLE_ENTITY =>
            declarationErrorCode(response.body) match {
              case Some("MONTHLY_RETURN_ALREADY_DECLARED") => Future.successful(AlreadyDeclared)
              case Some("DECLARATION_PERIOD_CLOSED")       =>
                Future.successful(DeclareMonthlyReturnSubmissionResult.OutsideDeclarationPeriod)
              case _                                       =>
                Future.failed(UpstreamErrorResponse(response.body, UNPROCESSABLE_ENTITY))
            }
          case status               => Future.failed(UpstreamErrorResponse(response.body, status))
        }
      }

  def sendSubmission(
    zReference: String,
    taxYear: String,
    month: Int,
    submissionId: String,
    body: Source[ByteString, ?]
  )(implicit hc: HeaderCarrier, ec: ExecutionContext): Future[Unit] =
    httpClient
      .put(
        url"${appConfig.returnsSubmissionService}/disa-returns-submission/monthly/$zReference/$taxYear/$month/submissions/$submissionId"
      )
      .setHeader(authorizationHeader)
      .withBody(body)
      .execute
      .flatMap { response =>
        if (response.status == OK || response.status == CONFLICT) {
          Future.successful(())
        } else {
          Future.failed(UpstreamErrorResponse(response.body, response.status))
        }
      }

  private def declarationErrorCode(body: String): Option[String] =
    Try((Json.parse(body) \ "code").as[String]).toOption

  private def readSubmissionId(response: CreateMonthlyReturnResponse): UUID =
    response.submissionId

  private def authorizationHeader: (String, String) =
    "Authorization" -> appConfig.internalAuthToken
}

object ReturnsSubmissionConnector {

  sealed trait CreateMonthlyReturnSubmissionResult

  object CreateMonthlyReturnSubmissionResult {
    final case class Created(submissionId: UUID) extends CreateMonthlyReturnSubmissionResult
    final case class AlreadyExists(submissionId: UUID) extends CreateMonthlyReturnSubmissionResult
    case object OutsideDeclarationPeriod extends CreateMonthlyReturnSubmissionResult
  }

  sealed trait DeclareMonthlyReturnSubmissionResult

  object DeclareMonthlyReturnSubmissionResult {
    case object Declared extends DeclareMonthlyReturnSubmissionResult
    case object AlreadyDeclared extends DeclareMonthlyReturnSubmissionResult
    case object MonthlyReturnNotFound extends DeclareMonthlyReturnSubmissionResult
    case object OutsideDeclarationPeriod extends DeclareMonthlyReturnSubmissionResult
  }
}
