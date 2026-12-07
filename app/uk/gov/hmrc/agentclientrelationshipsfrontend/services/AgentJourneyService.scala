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

package uk.gov.hmrc.agentclientrelationshipsfrontend.services

import play.api.mvc.Request
import uk.gov.hmrc.agentclientrelationshipsfrontend.config.AppConfig
import uk.gov.hmrc.agentclientrelationshipsfrontend.connectors.AgentMappingConnector
import uk.gov.hmrc.agentclientrelationshipsfrontend.controllers.journey.routes
import uk.gov.hmrc.agentclientrelationshipsfrontend.models.journey.*
import uk.gov.hmrc.agentclientrelationshipsfrontend.repositories.JourneyRepository
import uk.gov.hmrc.mongo.cache.DataKey

import javax.inject.{Inject, Singleton}
import scala.concurrent.{ExecutionContext, Future}

@Singleton
class AgentJourneyService @Inject()(val journeyRepository: JourneyRepository,
                                    val serviceConfig: ClientServiceConfigurationService,
                                    agentMappingConnector: AgentMappingConnector
                                   )(implicit ec: ExecutionContext, appConfig: AppConfig) extends JourneyService[AgentJourney] {

  override val dataKey: DataKey[AgentJourney] = DataKey("AgentJourneySessionData")

  def newJourney(journeyType: AgentJourneyType): AgentJourney = AgentJourney(
    journeyType = journeyType
  )

  def nextPageUrl(journeyType: AgentJourneyType)(implicit request: Request[Any]): Future[String] = {
    for {
      journey <- getJourney
    } yield journey match {
      case Some(journey) if journey.journeyType != journeyType =>
        routes.StartJourneyController.startJourney(journeyType).url
      case Some(journey) if journey.journeyComplete.nonEmpty =>
        appConfig.agentServicesAccountHomeUrl
      case Some(journey) =>

        if (journey.clientService.isEmpty) {
          routes.SelectClientTypeController.show(journeyType).url
        } else if (serviceConfig.requiresRefining(journey.clientService.get) && journey.refinedService.isEmpty)
          routes.ServiceRefinementController.show(journeyType).url
        else if (journey.clientDetailsResponse.isEmpty)
          routes.EnterClientIdController.show(journeyType).url
        else if (journey.clientDetailsResponse.exists(_.isMissingEacdKnownFacts.contains(true)))
          routes.CbcMissingKnownFactsController.show(journeyType).url // This is a temporary page to handle the case where we know the client has missing known facts, and so cannot proceed with the journey.
        else if (skipConfirmClient(journeyType, journey))
          routes.CheckYourAnswersController.show(journeyType).url
        else if (!journey.isKnownFactValid)
          routes.EnterClientFactController.show(journeyType).url
        else if (journey.clientConfirmed.isEmpty)
          routes.ConfirmClientController.show(journeyType).url
        else if (journey.clientConfirmed.contains(false))
          routes.StartJourneyController.startJourney(journeyType).url
        else if (journeyType == AgentJourneyType.AuthorisationRequest && serviceConfig.supportsAgentRoles(journey.getService) && journey.agentType.isEmpty)
          routes.SelectAgentRoleController.show(journeyType).url
        else if (journey.eligibleForMapping && !(journey.alreadyManageAuth.contains(false) || journey.abortMapping.contains(true)))
          routes.DoYouAlreadyManageController.show(journeyType).url
        else
          routes.CheckYourAnswersController.show(journeyType).url
      case _ =>
        routes.StartJourneyController.startJourney(journeyType).url
    }

  }

  def checkExitConditions(implicit request: AgentJourneyRequest[?]): Option[String] =
    request.journey.exitCheckState.flatMap:
      (clientDetails, service) =>
        request.journey
          .getExitType(
            request.journey.journeyType,
            clientDetails,
            serviceConfig.getSupportedAgentRoles(service)
          ).map:
            exitType =>
            routes.JourneyExitController.show(request.journey.journeyType, exitType).url

  def getMappingJourneyUrl(implicit request: AgentJourneyRequest[?]): Future[String] =
    agentMappingConnector.startAuthMappingJourney(
      clientsLegacyRelationships = request.journey.getClientDetailsResponse.clientsLegacyRelationships
        .getOrElse(throw new RuntimeException("Agent tried to start mapping for client without legacy relationships")),
      clientName = request.journey.getClientDetailsResponse.name
    )

  private def skipConfirmClient(journeyType: AgentJourneyType, journey: AgentJourney): Boolean =
    journeyType == AgentJourneyType.AgentCancelAuthorisation
    &&
    journey.clientDetailsResponse.exists(cdr =>
      cdr.name.isEmpty
      &&
      cdr.knownFacts.isEmpty
      &&
      cdr.knownFactType.isEmpty
    )
}
