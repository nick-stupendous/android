package org.owntracks.android.net.hosted

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.owntracks.android.data.EndpointState
import org.owntracks.android.data.EndpointStatus
import org.owntracks.android.data.repos.EndpointStateRepo
import org.owntracks.android.model.messages.MessageBase
import org.owntracks.android.net.ConnectionConfiguration
import org.owntracks.android.net.MessageProcessorEndpoint
import org.owntracks.android.preferences.types.ConnectionMode
import org.owntracks.android.services.MessageProcessor

/**
 * Host mode: the hosted relay (contacts and live sharing). It needs no server address, user name or
 * password, so there is nothing to be "incomplete". Sending is not wired up yet.
 */
class HostedMessageProcessorEndpoint(
    messageProcessor: MessageProcessor,
    private val endpointStateRepo: EndpointStateRepo,
    private val scope: CoroutineScope,
) : MessageProcessorEndpoint(messageProcessor) {
  override val modeId: ConnectionMode = ConnectionMode.HOSTED

  override fun activate() {
    scope.launch { endpointStateRepo.setState(EndpointStatus(EndpointState.IDLE)) }
  }

  override fun deactivate() {}

  /** Nothing to validate: Host has no connection settings. */
  override fun getEndpointConfiguration(): ConnectionConfiguration =
      object : ConnectionConfiguration {
        override fun validate() {}
      }

  override fun onFinalizeMessage(message: MessageBase): MessageBase = message

  override suspend fun sendMessage(message: MessageBase): Result<Unit> =
      Result.failure(NotReadyException())
}
