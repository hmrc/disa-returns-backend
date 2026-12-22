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

package uk.gov.hmrc.disareturnsbackend.services

import com.github.tomakehurst.wiremock.client.WireMock.{get as wireMockGet, *}
import com.github.tomakehurst.wiremock.stubbing.Scenario
import org.mongodb.scala.ObservableFuture
import play.api.http.Status.*
import play.api.libs.json.Json
import uk.gov.hmrc.disareturnsbackend.WireMockIntegrationSpec
import uk.gov.hmrc.disareturnsbackend.models.*
import uk.gov.hmrc.disareturnsbackend.repositories.MonthlyReturnSubmissionWorkItemRepository
import uk.gov.hmrc.disareturnsbackend.utils.Constants.{CSV_MIME_TYPE, XLSX_MIME_TYPE}
import uk.gov.hmrc.disareturnsbackend.utils.{ObjectStoreWireMockStubs, UpscanWireMockStubs}
import uk.gov.hmrc.mongo.workitem.ProcessingStatus

import java.security.MessageDigest
import java.util.Base64

class MonthlyReturnSubmissionProcessingISpec
    extends WireMockIntegrationSpec
    with ObjectStoreWireMockStubs
    with UpscanWireMockStubs {

  override def config: Map[String, Any] =
    super.config ++ Map("monthly-return-submission-work-item-job.pollInterval" -> "100 milliseconds")

  private val period                = s"$testZReference/$testTaxYear/$testMonth"
  private val monthlyPath           = s"$testServicePath/monthly/$period"
  private val filesPath             = s"$monthlyPath/files"
  private val submissionMonthlyPath = s"/disa-returns-submission/monthly/$period"
  private val submissionPath        = s"$submissionMonthlyPath/submissions/$testUploadReference"
  private val objectStorePath       = s"/object-store/object/disa-returns-backend/$testUploadReference"
  private val workItems             = inject[MonthlyReturnSubmissionWorkItemRepository].collection

  "monthly return submission processing" should {
    Seq("csv" -> CSV_MIME_TYPE, "xlsx" -> XLSX_MIME_TYPE).foreach { case (extension, mimeType) =>
      s"declare only validated uploads and submit the $extension data as NDJSON" in {
        createValidatedUpload(extension, mimeType)
        postJson(filesPath, Json.obj(referenceFieldName -> "pending-upload")).status shouldBe CREATED
        stubSubmission(OK)

        postJson(s"$monthlyPath/declarations", Json.obj()).status shouldBe NO_CONTENT

        verifyDeclaration(nilReturn = false, pendingSubmissionIds = Seq(testUploadReference))
        awaitTransfer(ProcessingStatus.Succeeded, FileUploadStatus.Submitted)
        verify(
          1,
          putRequestedFor(urlEqualTo(submissionPath))
            .withHeader("Content-Type", containing("application/x-ndjson"))
        )
        val lines = findAll(putRequestedFor(urlEqualTo(submissionPath))).get(0).getBodyAsString.linesIterator.toList
        lines should have size 1
        val row = Json.parse(lines.head)
        (row \ "accountNumber").as[String]                           shouldBe "ACC-CASH-OPEN"
        (row \ "totalCurrentYearSubscriptionsToDate").as[BigDecimal] shouldBe BigDecimal(100)
        (row \ "flexibleIsa").as[Boolean]                            shouldBe true
      }
    }

    "declare a nil return without queuing any transfers" in {
      postJson(monthlyPath, Json.obj(nilReturnFieldName -> true)).status shouldBe CREATED

      postJson(s"$monthlyPath/declarations", Json.obj()).status shouldBe NO_CONTENT

      verifyDeclaration(nilReturn = true, pendingSubmissionIds = Seq.empty)
      workItems.countDocuments().head().futureValue shouldBe 0L
    }

    "recover an outstanding transfer without redeclaring an already declared return" in {
      createValidatedUpload()
      stubReturnsSubmissionGetMonthlyReturn(Json.obj(declaredOnFieldName -> testCreatedOnString))
      stubSubmission(OK)

      postJson(s"$monthlyPath/declarations", Json.obj()).status shouldBe CONFLICT

      verify(0, postRequestedFor(urlEqualTo(s"$submissionMonthlyPath/declarations")))
      awaitTransfer(ProcessingStatus.Succeeded, FileUploadStatus.Submitted)
      verify(1, putRequestedFor(urlEqualTo(submissionPath)))
    }

    "retry a transient Object Store download failure" in {
      createValidatedUpload()
      stubFor(
        wireMockGet(urlEqualTo(objectStorePath))
          .inScenario("object-store submission download retry")
          .whenScenarioStateIs(Scenario.STARTED)
          .willReturn(aResponse().withStatus(INTERNAL_SERVER_ERROR))
          .willSetStateTo("recovered")
      )
      stubSubmission(OK)

      postJson(s"$monthlyPath/declarations", Json.obj()).status shouldBe NO_CONTENT

      awaitTransfer(ProcessingStatus.Succeeded, FileUploadStatus.Submitted)
      verify(2, getRequestedFor(urlEqualTo(objectStorePath)))
      verify(1, putRequestedFor(urlEqualTo(submissionPath)))
    }

    "complete the transfer when submission already has the file" in {
      createValidatedUpload()
      stubSubmission(CONFLICT)

      postJson(s"$monthlyPath/declarations", Json.obj()).status shouldBe NO_CONTENT

      awaitTransfer(ProcessingStatus.Succeeded, FileUploadStatus.Submitted)
      verify(1, putRequestedFor(urlEqualTo(submissionPath)))
    }

    Seq(
      BAD_REQUEST           -> ProcessingStatus.PermanentlyFailed,
      TOO_MANY_REQUESTS     -> ProcessingStatus.Failed,
      INTERNAL_SERVER_ERROR -> ProcessingStatus.Failed
    ).foreach { case (status, expectedStatus) =>
      s"mark the transfer $expectedStatus and keep the upload validated when submission returns $status" in {
        createValidatedUpload()
        stubSubmission(status)

        postJson(s"$monthlyPath/declarations", Json.obj()).status shouldBe NO_CONTENT

        awaitTransfer(expectedStatus, FileUploadStatus.ValidationSuccess)
        verify(putRequestedFor(urlEqualTo(submissionPath)))
      }
    }

    "leave validated files unqueued when submission rejects the declaration" in {
      createValidatedUpload()
      stubReturnsSubmissionDeclareMonthlyReturn(NOT_FOUND)

      postJson(s"$monthlyPath/declarations", Json.obj()).status shouldBe NOT_FOUND

      workItems.countDocuments().head().futureValue shouldBe 0L
      uploadStatus                                  shouldBe FileUploadStatus.ValidationSuccess
      verify(0, getRequestedFor(urlEqualTo(objectStorePath)))
      verify(0, putRequestedFor(urlEqualTo(submissionPath)))
    }
  }

  private def uploadStatus: FileUploadStatus = {
    val response = get(s"$filesPath/$testUploadReference")
    response.status shouldBe OK
    (response.json \ statusFieldName).as[FileUploadStatus]
  }

  private def awaitTransfer(status: ProcessingStatus, expectedUpload: FileUploadStatus): Unit = {
    eventually {
      workItems.find().toFuture().futureValue.map(_.status) shouldBe Seq(status)
    }
    uploadStatus shouldBe expectedUpload
  }

  private def verifyDeclaration(nilReturn: Boolean, pendingSubmissionIds: Seq[String]): Unit = {
    val expected = Json.obj(nilReturnFieldName -> nilReturn, "pendingSubmissionIds" -> pendingSubmissionIds)
    verify(
      1,
      postRequestedFor(urlEqualTo(s"$submissionMonthlyPath/declarations"))
        .withRequestBody(equalToJson(expected.toString))
    )
  }

  private def stubSubmission(status: Int): Unit =
    stubFor(put(urlEqualTo(submissionPath)).willReturn(aResponse().withStatus(status)))

  private def createValidatedUpload(extension: String = "csv", mimeType: String = CSV_MIME_TYPE): Unit = {
    val name                   = s"isa-open-valid.$extension"
    val content                = readResourceBytes(s"file-upload/monthly/$name")
    val downloadUrl            = stubUpscanDownload(s"/upscan/$name", content, mimeType)
    val callback: UpscanResult = UpscanSuccess(
      testUploadReference,
      downloadUrl,
      UpscanDetails(name, mimeType, testCreatedOn, testChecksum, content.length.toLong)
    )
    stubObjectStorePut(testUploadReference)
    postJson(monthlyPath, nilReturnFalseRequest).status                                         shouldBe CREATED
    postJson(filesPath, Json.obj(referenceFieldName -> testUploadReference)).status             shouldBe CREATED
    postJson(s"$testServicePath/monthly/upscan/callback/$period", Json.toJson(callback)).status shouldBe ACCEPTED
    eventually(uploadStatus shouldBe FileUploadStatus.ValidationSuccess)

    val stored = objectStorePutRequestBody(testUploadReference)
    stubFor(
      wireMockGet(urlEqualTo(objectStorePath))
        .willReturn(
          aResponse()
            .withStatus(OK)
            .withHeader("Content-Type", mimeType)
            .withHeader("Content-Length", stored.length.toString)
            .withHeader("Content-MD5", md5Base64(stored))
            .withHeader("Last-Modified", "Sun, 17 May 2026 12:00:00 GMT")
            .withBody(stored)
        )
    )
  }

  private def md5Base64(value: Array[Byte]): String =
    Base64.getEncoder.encodeToString(MessageDigest.getInstance("MD5").digest(value))
}
