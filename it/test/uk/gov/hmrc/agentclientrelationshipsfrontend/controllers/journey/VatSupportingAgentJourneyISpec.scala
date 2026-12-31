/*
 * Copyright 2024 HM Revenue & Customs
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

package uk.gov.hmrc.agentclientrelationshipsfrontend.controllers.journey

import play.api.libs.json.Json
import play.api.test.Helpers.*
import uk.gov.hmrc.agentclientrelationshipsfrontend.config.Constants.AgentRoleFieldName
import uk.gov.hmrc.agentclientrelationshipsfrontend.controllers.routes as fastTrackRoutes
import uk.gov.hmrc.agentclientrelationshipsfrontend.controllers.testOnly.routes as testRoutes
import uk.gov.hmrc.agentclientrelationshipsfrontend.models.{ClientDetailsResponse, CreateAuthorisationRequest, KnownFactType}
import uk.gov.hmrc.agentclientrelationshipsfrontend.models.journey.AgentJourney
import uk.gov.hmrc.agentclientrelationshipsfrontend.models.journey.JourneyExitType.NotFound
import uk.gov.hmrc.agentclientrelationshipsfrontend.models.journey.AgentJourneyType.AuthorisationRequest
import uk.gov.hmrc.agentclientrelationshipsfrontend.services.{AgentJourneyService, ServiceConstants}
import uk.gov.hmrc.agentclientrelationshipsfrontend.utils.{AgentClientRelationshipStub, AuthStubs, ComponentSpecHelper}
import uk.gov.hmrc.agentclientrelationshipsfrontend.utils.WiremockHelper.{stubPost, verifyPost}

class VatSupportingAgentJourneyISpec extends ComponentSpecHelper with AuthStubs with AgentClientRelationshipStub with ServiceConstants:

  override def extraConfig(): Map[String, String] = Map("features.vat-supporting-agent" -> "true")

  private val journeyService = app.injector.instanceOf[AgentJourneyService]
  private val vrn = "123456789"
  private val postcode = "AA11AA"
  private val clientName = "VAT client"
  private val journey = AgentJourney(
    journeyType = AuthorisationRequest,
    clientType = Some("business"),
    clientService = Some(HMRCMTDVAT),
    clientId = Some(vrn),
    clientDetailsResponse = Some(ClientDetailsResponse(clientName, None, None, Seq(postcode), Some(KnownFactType.PostalCode), false, None)),
    knownFact = Some(postcode),
    clientConfirmed = Some(true)
  )

  "VAT authorisation with supporting roles enabled" should:

    "return direct submissions without a valid role to role selection" in:
      authoriseAsAgent()
      for role <- Seq(None, Some(HMRCMTDITSUPP)) do
        await(journeyService.saveJourney(journey.copy(agentType = role)))
        val result = post(routes.CheckYourAnswersController.onSubmit(AuthorisationRequest).url)(Map.empty[String, Seq[String]])
        result.status shouldBe SEE_OTHER
        result.header("Location").value shouldBe routes.SelectAgentRoleController.show(AuthorisationRequest).url

    for role <- Seq(HMRCMTDVAT, HMRCMTDVATSUPP) do
      s"send the selected enrolment $role when creating an invitation" in:
        authoriseAsAgent()
        await(journeyService.saveJourney(journey))
        val selected = post(routes.SelectAgentRoleController.onSubmit(AuthorisationRequest).url)(Map(AgentRoleFieldName -> Seq(role)))
        selected.status shouldBe SEE_OTHER
        selected.header("Location").value shouldBe routes.CheckYourAnswersController.show(AuthorisationRequest).url

        val invitationUrl = s"/agent-client-relationships/agent/$testArn/authorisation-request"
        stubPost(invitationUrl, CREATED, Json.obj("invitationId" -> "AB1234567890").toString)
        val submitted = post(routes.CheckYourAnswersController.onSubmit(AuthorisationRequest).url)(Map.empty[String, Seq[String]])
        submitted.status shouldBe SEE_OTHER
        submitted.header("Location").value shouldBe routes.ConfirmationController.show(AuthorisationRequest).url
        verifyPost(invitationUrl, Some(Json.toJson(CreateAuthorisationRequest(vrn, "vrn", clientName, role, "business")).toString))

  "VAT fast-track with supporting roles enabled" should:

    val fastTrackForm = Map(
      "clientType" -> Seq("business"),
      "service" -> Seq(HMRCMTDVAT),
      "clientIdentifier" -> Seq(vrn),
      "clientIdentifierType" -> Seq("vrn"),
      "knownFact" -> Seq(postcode)
    )

    "open client confirmation for valid VAT details" in:
      authoriseAsAgent()
      givenClientRelationshipFor(HMRCMTDVAT, vrn, Json.toJson(journey.getClientDetailsResponse).toString)
      val result = post(fastTrackRoutes.AgentFastTrackController.agentFastTrack.url)(fastTrackForm)
      result.status shouldBe SEE_OTHER
      result.header("Location").value shouldBe routes.ConfirmClientController.show(AuthorisationRequest).url
      await(journeyService.getJourney).flatMap(_.agentType) shouldBe None

    "reject an invalid VRN" in:
      authoriseAsAgent()
      val errorUrl = testRoutes.TestOnlyController.getFastTrackForm().url
      val result = post(fastTrackRoutes.AgentFastTrackController.agentFastTrack.url)(
        fastTrackForm.updated("clientIdentifier", Seq("123"))
      )(Seq("error" -> errorUrl))
      result.status shouldBe SEE_OTHER
      result.header("Location").value should startWith (s"$errorUrl?issue=")

    "redirect invalid known facts to the VAT journey exit" in:
      authoriseAsAgent()
      givenClientRelationshipFor(HMRCMTDVAT, vrn, Json.toJson(journey.getClientDetailsResponse).toString)
      val result = post(fastTrackRoutes.AgentFastTrackController.agentFastTrack.url)(
        fastTrackForm.updated("knownFact", Seq("WrongKnownFacts"))
      )
      result.status shouldBe SEE_OTHER
      result.header("Location").value shouldBe routes.JourneyExitController.show(
        AuthorisationRequest,
        NotFound
      ).url
