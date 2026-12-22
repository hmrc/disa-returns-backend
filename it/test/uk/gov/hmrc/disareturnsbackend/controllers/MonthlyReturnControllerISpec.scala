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

package uk.gov.hmrc.disareturnsbackend.controllers

import play.api.http.HeaderNames.LOCATION
import play.api.http.Status.*
import play.api.libs.json.{JsValue, Json}
import play.api.libs.ws.WSResponse
import play.api.libs.ws.readableAsString
import uk.gov.hmrc.disareturnsbackend.BaseIntegrationSpec

class MonthlyReturnControllerISpec extends BaseIntegrationSpec {

  private val monthlyPath                 = s"$testServicePath/monthly/$testZReference/$testTaxYear/$testMonth"
  private val outOfPeriodMonthlyPath      = s"$testServicePath/monthly/$testZReference/$testTaxYear/6"
  private val invalidMonthlyPath          =
    s"$testServicePath/monthly/$invalidTestZReference/$invalidTestTaxYear/$invalidTestMonth"
  private val nilReturnPath               = s"$monthlyPath/nilReturn"
  private val isoInstantPattern           = "\\d{4}-\\d{2}-\\d{2}T.*Z"
  private val declarationsPath            = s"$monthlyPath/declarations"
  private val outOfPeriodDeclarationsPath = s"$outOfPeriodMonthlyPath/declarations"
  private val filesPath                   = s"$monthlyPath/files"
  private val outOfPeriodFilesPath        = s"$outOfPeriodMonthlyPath/files"
  private val filePath                    = s"$filesPath/$testUploadReference"

  private val nilReturnTrueRequest         = Json.obj(nilReturnFieldName -> true)
  private val invalidNilReturnRequest      = Json.obj(nilReturnFieldName -> "false")
  private val nilReturnValueTrueRequest    = Json.obj(valueFieldName -> true)
  private val nilReturnValueFalseRequest   = Json.obj(valueFieldName -> false)
  private val invalidNilReturnValueRequest = Json.obj(valueFieldName -> "yes")
  private val createFileUploadRequest      = Json.obj(referenceFieldName -> testUploadReference)

  "secured monthly return endpoints" should {

    securedEndpoints.foreach { endpoint =>
      s"return 401 Unauthorized when ${endpoint.name} has no bearer token" in {
        val result = endpoint.requestWithoutAuthorization()

        result.status shouldBe UNAUTHORIZED
      }
    }

    securedEndpoints.foreach { endpoint =>
      s"return 401 Unauthorized when ${endpoint.name} has an invalid bearer token" in {
        stubInvalidBearerToken()

        val result = endpoint.requestWithAuthorization(invalidTestBearerToken)

        result.status shouldBe UNAUTHORIZED
      }
    }

    securedEndpoints.foreach { endpoint =>
      s"return 403 Forbidden when ${endpoint.name} has a bearer token without a matching DISA enrolment" in {
        stubAuth(wrongTestZReference)

        val result = endpoint.requestWithDefaultAuthorization()

        result.status shouldBe FORBIDDEN
      }
    }
  }

  "GET to monthly return" should {

    "return 503 when the declaration status cannot be retrieved" in {
      postJson(monthlyPath, nilReturnFalseRequest).status shouldBe CREATED
      stubReturnsSubmissionGetMonthlyReturn(Json.obj(), INTERNAL_SERVER_ERROR)

      get(monthlyPath).status shouldBe SERVICE_UNAVAILABLE
    }

    "return 200 OK when the MonthlyReturn exists" in {
      val createResult = postJson(monthlyPath, nilReturnFalseRequest)
      val submissionId = (createResult.json \ submissionIdFieldName).as[String]

      val result = get(monthlyPath)

      result.status                                    shouldBe OK
      (result.json \ zReferenceFieldName).as[String]   shouldBe testZReference
      (result.json \ submissionIdFieldName).as[String] shouldBe submissionId
      (result.json \ taxYearFieldName).as[String]      shouldBe testTaxYear
      (result.json \ monthFieldName).as[Int]           shouldBe testMonth
      (result.json \ nilReturnFieldName).as[Boolean]   shouldBe false
      (result.json \ createdOnFieldName).as[String]      should fullyMatch regex isoInstantPattern
      (result.json \ lastUpdatedFieldName).as[String]    should fullyMatch regex isoInstantPattern
    }

    "return 404 Not Found when the MonthlyReturn does not exist" in {
      val result = get(monthlyPath)

      result.status shouldBe NOT_FOUND
    }

    "return 400 Bad Request when path parameters are invalid" in {
      val result = get(invalidMonthlyPath)

      result.status shouldBe BAD_REQUEST
      result.body     should include(zReferenceFieldName)
      result.body     should include(taxYearFieldName)
    }
  }

  "POST to monthly return" should {

    "restore a missing backend return using the existing submission ID on conflict" in {
      stubReturnsSubmissionCreateMonthlyReturn(CONFLICT)

      val result = postJson(monthlyPath, nilReturnFalseRequest)

      result.status                                              shouldBe CREATED
      (result.json \ submissionIdFieldName).as[String]           shouldBe testSubmissionId.toString
      (get(monthlyPath).json \ submissionIdFieldName).as[String] shouldBe testSubmissionId.toString
    }

    Seq(UNPROCESSABLE_ENTITY -> UNPROCESSABLE_ENTITY, INTERNAL_SERVER_ERROR -> SERVICE_UNAVAILABLE)
      .foreach { case (upstreamStatus, expectedStatus) =>
        s"return $expectedStatus without persisting a return when submission responds with $upstreamStatus" in {
          stubReturnsSubmissionCreateMonthlyReturn(upstreamStatus)

          postJson(monthlyPath, nilReturnFalseRequest).status shouldBe expectedStatus

          get(monthlyPath).status shouldBe NOT_FOUND
        }
      }

    "return 503 without persisting a return when submission returns an invalid ID" in {
      stubReturnsSubmissionCreateMonthlyReturn(submissionId = "invalid")

      postJson(monthlyPath, nilReturnFalseRequest).status shouldBe SERVICE_UNAVAILABLE

      get(monthlyPath).status shouldBe NOT_FOUND
    }

    "return 201 Created with the resource Location when the MonthlyReturn is created" in {
      val result = postJson(monthlyPath, nilReturnTrueRequest)

      result.status                                  shouldBe CREATED
      result.header(LOCATION)                        shouldBe Some(monthlyPath)
      (result.json \ submissionIdFieldName).as[String] should not be empty
    }

    "return 409 Conflict when the MonthlyReturn already exists" in {
      postJson(monthlyPath, nilReturnFalseRequest)

      val result = postJson(monthlyPath, nilReturnTrueRequest)

      result.status shouldBe CONFLICT
    }

    "return 409 Conflict when disa-returns-submission already has a declared MonthlyReturn" in {
      stubReturnsSubmissionGetMonthlyReturn(declaredSubmissionMonthlyReturn)

      val result = postJson(monthlyPath, nilReturnFalseRequest)

      result.status shouldBe CONFLICT
    }

    "return 422 Unprocessable Entity when the tax year and month are not the previous monthly period" in {
      val result = postJson(outOfPeriodMonthlyPath, nilReturnFalseRequest)

      result.status shouldBe UNPROCESSABLE_ENTITY
    }

    "return 400 Bad Request when nilReturn is not a boolean" in {
      val result = postJson(monthlyPath, invalidNilReturnRequest)

      result.status shouldBe BAD_REQUEST
    }

  }

  "PUT to monthly return nilReturn" should {

    "preserve uploads when submission cannot confirm whether the return is declared" in {
      postJson(monthlyPath, nilReturnFalseRequest).status shouldBe CREATED
      postJson(filesPath, createFileUploadRequest).status shouldBe CREATED
      stubReturnsSubmissionGetMonthlyReturn(Json.obj(), INTERNAL_SERVER_ERROR)

      putJson(nilReturnPath, nilReturnValueTrueRequest).status shouldBe SERVICE_UNAVAILABLE

      get(filePath).status                                     shouldBe OK
      stubReturnsSubmissionGetMonthlyReturn(Json.obj())
      (get(monthlyPath).json \ nilReturnFieldName).as[Boolean] shouldBe false
    }

    "return 200 OK and remove file uploads when setting nilReturn to true" in {
      val createResult = postJson(monthlyPath, nilReturnFalseRequest)
      val submissionId = (createResult.json \ submissionIdFieldName).as[String]
      postJson(filesPath, createFileUploadRequest).status shouldBe CREATED

      val result = putJson(nilReturnPath, nilReturnValueTrueRequest)

      result.status                                         shouldBe OK
      (result.json \ submissionIdFieldName).as[String]      shouldBe submissionId
      (result.json \ nilReturnFieldName).as[Boolean]        shouldBe true
      (result.json \ fileUploadsFieldName).as[Seq[JsValue]] shouldBe empty
      (result.json \ createdOnFieldName).as[String]           should fullyMatch regex isoInstantPattern
    }

    "return 200 OK when setting nilReturn to false" in {
      val createResult = postJson(monthlyPath, nilReturnTrueRequest)
      val submissionId = (createResult.json \ submissionIdFieldName).as[String]

      val result = putJson(nilReturnPath, nilReturnValueFalseRequest)

      result.status                                         shouldBe OK
      (result.json \ submissionIdFieldName).as[String]      shouldBe submissionId
      (result.json \ nilReturnFieldName).as[Boolean]        shouldBe false
      (result.json \ fileUploadsFieldName).as[Seq[JsValue]] shouldBe empty
      (result.json \ createdOnFieldName).as[String]           should fullyMatch regex isoInstantPattern
    }

    "return 404 Not Found when the MonthlyReturn does not exist" in {
      val result = putJson(nilReturnPath, nilReturnValueTrueRequest)

      result.status shouldBe NOT_FOUND
    }

    "return 422 Unprocessable Entity when the MonthlyReturn has already been declared" in {
      postJson(monthlyPath, nilReturnFalseRequest).status shouldBe CREATED
      postJson(declarationsPath, Json.obj()).status       shouldBe NO_CONTENT
      stubReturnsSubmissionGetMonthlyReturn(declaredSubmissionMonthlyReturn)

      val result = putJson(nilReturnPath, nilReturnValueTrueRequest)

      result.status shouldBe UNPROCESSABLE_ENTITY
    }

    "return 422 Unprocessable Entity when disa-returns-submission already has a declared MonthlyReturn" in {
      postJson(monthlyPath, nilReturnFalseRequest).status shouldBe CREATED
      stubReturnsSubmissionGetMonthlyReturn(declaredSubmissionMonthlyReturn)

      val result = putJson(nilReturnPath, nilReturnValueTrueRequest)

      result.status shouldBe UNPROCESSABLE_ENTITY
    }

    "return 400 Bad Request when the nilReturn update value is invalid" in {
      val result = putJson(nilReturnPath, invalidNilReturnValueRequest)

      result.status shouldBe BAD_REQUEST
    }

    "return 400 Bad Request when the nilReturn update value is missing" in {
      val result = putJson(nilReturnPath, Json.obj())

      result.status shouldBe BAD_REQUEST
    }
  }

  "POST to monthly return declarations" should {

    "return 204 No Content when the MonthlyReturn exists" in {
      postJson(monthlyPath, nilReturnFalseRequest)

      val result = postJson(declarationsPath, Json.obj())

      result.status shouldBe NO_CONTENT

      stubReturnsSubmissionGetMonthlyReturn(declaredSubmissionMonthlyReturn)

      val getResult = get(monthlyPath)
      (getResult.json \ declaredOnFieldName).as[String] shouldBe testCreatedOnString
    }

    "return 422 Unprocessable Entity when submission reports that the declaration window is closed" in {
      postJson(monthlyPath, nilReturnFalseRequest)
      stubReturnsSubmissionReportingStatus(open = false)

      val result = postJson(declarationsPath, Json.obj())

      result.status shouldBe UNPROCESSABLE_ENTITY
    }

    "return 422 Unprocessable Entity when submission rejects the declaration because its period is closed" in {
      postJson(monthlyPath, nilReturnFalseRequest)
      stubReturnsSubmissionDeclareMonthlyReturn(
        UNPROCESSABLE_ENTITY,
        Json.obj("code" -> "DECLARATION_PERIOD_CLOSED")
      )

      val result = postJson(declarationsPath, Json.obj())

      result.status shouldBe UNPROCESSABLE_ENTITY
    }

    "return 409 Conflict when submission reports that the MonthlyReturn was already declared" in {
      postJson(monthlyPath, nilReturnFalseRequest)
      stubReturnsSubmissionDeclareMonthlyReturn(
        UNPROCESSABLE_ENTITY,
        Json.obj("code" -> "MONTHLY_RETURN_ALREADY_DECLARED")
      )

      val result = postJson(declarationsPath, Json.obj())

      result.status shouldBe CONFLICT
    }

    "return 503 Service Unavailable when submission returns an unknown declaration error code" in {
      postJson(monthlyPath, nilReturnFalseRequest)
      stubReturnsSubmissionDeclareMonthlyReturn(UNPROCESSABLE_ENTITY, Json.obj("code" -> "UNKNOWN"))

      val result = postJson(declarationsPath, Json.obj())

      result.status shouldBe SERVICE_UNAVAILABLE
    }

    "return 409 Conflict when the MonthlyReturn has already been declared" in {
      postJson(monthlyPath, nilReturnFalseRequest)
      postJson(declarationsPath, Json.obj()).status shouldBe NO_CONTENT
      stubReturnsSubmissionGetMonthlyReturn(declaredSubmissionMonthlyReturn)

      val result = postJson(declarationsPath, Json.obj())

      result.status shouldBe CONFLICT

      val getResult = get(monthlyPath)
      (getResult.json \ declaredOnFieldName).as[String] shouldBe testCreatedOnString
    }

    "return 409 Conflict when disa-returns-submission already has a declared MonthlyReturn" in {
      postJson(monthlyPath, nilReturnFalseRequest)
      stubReturnsSubmissionGetMonthlyReturn(declaredSubmissionMonthlyReturn)

      val result = postJson(declarationsPath, Json.obj())

      result.status shouldBe CONFLICT
    }

    "return 404 Not Found when the MonthlyReturn does not exist" in {
      val result = postJson(declarationsPath, Json.obj())

      result.status shouldBe NOT_FOUND
    }

    "return 422 Unprocessable Entity when the tax year and month are not the previous monthly period" in {
      val result = postJson(outOfPeriodDeclarationsPath, Json.obj())

      result.status shouldBe UNPROCESSABLE_ENTITY
    }

    "return 400 Bad Request when path parameters are invalid" in {
      val result = postJson(s"$invalidMonthlyPath/declarations", Json.obj())

      result.status shouldBe BAD_REQUEST
      result.body     should include(zReferenceFieldName)
      result.body     should include(taxYearFieldName)
    }
  }

  "POST to monthly return files" should {

    "return 400 without creating an upload when the reference is missing" in {
      postJson(monthlyPath, nilReturnFalseRequest).status shouldBe CREATED

      postJson(filesPath, Json.obj()).status shouldBe BAD_REQUEST

      (get(monthlyPath).json \ fileUploadsFieldName).as[Seq[JsValue]] shouldBe empty
    }

    "return 201 Created with the file Location when the file upload is created" in {
      postJson(monthlyPath, nilReturnFalseRequest)

      val result = postJson(filesPath, createFileUploadRequest)

      result.status           shouldBe CREATED
      result.header(LOCATION) shouldBe Some(filePath)
    }

    "return 404 Not Found when the MonthlyReturn does not exist" in {
      val result = postJson(filesPath, createFileUploadRequest)

      result.status shouldBe NOT_FOUND
    }

    "return 422 Unprocessable Entity when the tax year and month are not the previous monthly period" in {
      val result = postJson(outOfPeriodFilesPath, createFileUploadRequest)

      result.status shouldBe UNPROCESSABLE_ENTITY
    }

    "return 409 Conflict when the file upload reference already exists" in {
      postJson(monthlyPath, nilReturnFalseRequest)
      postJson(filesPath, createFileUploadRequest).status shouldBe CREATED

      val result = postJson(filesPath, createFileUploadRequest)

      result.status shouldBe CONFLICT
    }

    "return 422 Unprocessable Entity when the MonthlyReturn has already been declared" in {
      postJson(monthlyPath, nilReturnFalseRequest)
      postJson(declarationsPath, Json.obj()).status shouldBe NO_CONTENT
      stubReturnsSubmissionGetMonthlyReturn(declaredSubmissionMonthlyReturn)

      val result = postJson(filesPath, createFileUploadRequest)

      result.status shouldBe UNPROCESSABLE_ENTITY
    }

    "return 422 Unprocessable Entity when disa-returns-submission already has a declared MonthlyReturn" in {
      postJson(monthlyPath, nilReturnFalseRequest)
      stubReturnsSubmissionGetMonthlyReturn(declaredSubmissionMonthlyReturn)

      val result = postJson(filesPath, createFileUploadRequest)

      result.status shouldBe UNPROCESSABLE_ENTITY
    }
  }

  "GET to monthly return files" should {

    "return 200 OK when the file upload exists" in {
      postJson(monthlyPath, nilReturnFalseRequest)
      val createResult = postJson(filesPath, createFileUploadRequest)

      val result = get(createResult.header(LOCATION).get)

      result.status                                 shouldBe OK
      (result.json \ referenceFieldName).as[String] shouldBe testUploadReference
      (result.json \ statusFieldName).as[String]    shouldBe createdStatusString
    }

    "return 404 Not Found when the MonthlyReturn does not exist" in {
      val result = get(filePath)

      result.status shouldBe NOT_FOUND
    }

    "return 404 Not Found when the file upload does not exist" in {
      postJson(monthlyPath, nilReturnFalseRequest)

      val result = get(filePath)

      result.status shouldBe NOT_FOUND
    }
  }

  "DELETE to monthly return files" should {

    "return 204 No Content and delete the file upload when it exists" in {
      postJson(monthlyPath, nilReturnFalseRequest)
      postJson(filesPath, createFileUploadRequest).status shouldBe CREATED

      val deleteResult = delete(filePath)

      deleteResult.status shouldBe NO_CONTENT

      val getResult = get(filePath)
      getResult.status shouldBe NOT_FOUND
    }

    "return 404 Not Found when the file upload does not exist" in {
      postJson(monthlyPath, nilReturnFalseRequest)

      val result = delete(filePath)

      result.status shouldBe NOT_FOUND
    }
  }

  private val declaredSubmissionMonthlyReturn = Json.obj(
    zReferenceFieldName   -> testZReference,
    submissionIdFieldName -> testSubmissionId,
    taxYearFieldName      -> testTaxYear,
    monthFieldName        -> testMonth,
    declaredOnFieldName   -> testCreatedOnString,
    lastUpdatedFieldName  -> testCreatedOnString
  )

  private case class SecuredEndpoint(
    name: String,
    requestWithoutAuthorization: () => WSResponse,
    requestWithDefaultAuthorization: () => WSResponse,
    requestWithAuthorization: String => WSResponse
  )

  private lazy val securedEndpoints: Seq[SecuredEndpoint] = Seq(
    SecuredEndpoint(
      "GET /monthly/:zReference/:taxYear/:month",
      () => getWithoutAuthorization(monthlyPath),
      () => get(monthlyPath),
      authorization => getWithAuthorization(monthlyPath, authorization)
    ),
    SecuredEndpoint(
      "POST /monthly/:zReference/:taxYear/:month",
      () => postJsonWithoutAuthorization(monthlyPath, nilReturnFalseRequest),
      () => postJson(monthlyPath, nilReturnFalseRequest),
      authorization => postJsonWithAuthorization(monthlyPath, nilReturnFalseRequest, authorization)
    ),
    SecuredEndpoint(
      "POST /monthly/:zReference/:taxYear/:month/declarations",
      () => postJsonWithoutAuthorization(declarationsPath, Json.obj()),
      () => postJson(declarationsPath, Json.obj()),
      authorization => postJsonWithAuthorization(declarationsPath, Json.obj(), authorization)
    ),
    SecuredEndpoint(
      "POST /monthly/:zReference/:taxYear/:month/files",
      () => postJsonWithoutAuthorization(filesPath, createFileUploadRequest),
      () => postJson(filesPath, createFileUploadRequest),
      authorization => postJsonWithAuthorization(filesPath, createFileUploadRequest, authorization)
    ),
    SecuredEndpoint(
      "GET /monthly/:zReference/:taxYear/:month/files/:reference",
      () => getWithoutAuthorization(filePath),
      () => get(filePath),
      authorization => getWithAuthorization(filePath, authorization)
    ),
    SecuredEndpoint(
      "DELETE /monthly/:zReference/:taxYear/:month/files/:reference",
      () => deleteWithoutAuthorization(filePath),
      () => delete(filePath),
      authorization => deleteWithAuthorization(filePath, authorization)
    ),
    SecuredEndpoint(
      "PUT /monthly/:zReference/:taxYear/:month/nilReturn",
      () => putJsonWithoutAuthorization(nilReturnPath, nilReturnValueTrueRequest),
      () => putJson(nilReturnPath, nilReturnValueTrueRequest),
      authorization => putJsonWithAuthorization(nilReturnPath, nilReturnValueTrueRequest, authorization)
    )
  )
}
