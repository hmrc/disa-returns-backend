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

package uk.gov.hmrc.disareturnsbackend.utils

import play.api.libs.json.*
import uk.gov.hmrc.disareturnsbackend.validators.NpsAmountValidation

private val MaxAmount = BigDecimal("99999999999999.98")

opaque type NpsAmount = BigDecimal

object NpsAmount:
  def apply(field: String, value: BigDecimal): Either[String, NpsAmount] =
    NpsAmountValidation.validate(field, value, BigDecimal(0), MaxAmount)

  extension (a: NpsAmount) def value: BigDecimal = a

  given Writes[NpsAmount] = Writes(a => JsNumber(a))
  given Reads[NpsAmount]  = NpsAmountValidation.reads("amount", apply("amount", _))

opaque type LisaNpsBonusAmount = BigDecimal

object LisaNpsBonusAmount:
  def apply(field: String, value: BigDecimal): Either[String, LisaNpsBonusAmount] =
    NpsAmountValidation.validate(field, value, -MaxAmount, MaxAmount)

  extension (a: LisaNpsBonusAmount) def value: BigDecimal = a

  given Writes[LisaNpsBonusAmount] = Writes(a => JsNumber(a))
  given Reads[LisaNpsBonusAmount]  = NpsAmountValidation.reads("amount", apply("amount", _))
