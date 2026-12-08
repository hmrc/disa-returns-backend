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

package uk.gov.hmrc.disareturnsbackend.validators

import play.api.libs.json.*

object NpsAmountValidation:
  def validate(field: String, value: BigDecimal, min: BigDecimal, max: BigDecimal): Either[String, BigDecimal] =
    if value.bigDecimal.stripTrailingZeros.scale > 2 then
      Left(s"$field must have at most 2 decimal places but was $value")
    else if value < min || value > max then Left(s"$field must be between $min and $max but was $value")
    else Right(value.setScale(2))

  def reads[A](field: String, build: BigDecimal => Either[String, A]): Reads[A] = Reads {
    case JsNumber(n) => build(n).fold(msg => JsError(msg), JsSuccess(_))
    case _           => JsError("error.expected.jsnumber")
  }
