package team.startup.application

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.springframework.http.HttpStatus
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.SimpleTransactionStatus
import org.springframework.web.server.ResponseStatusException
import team.startup.application.domain.application.presentation.dto.ManagedOwnerParticipant
import team.startup.application.domain.application.presentation.dto.ManagedParticipantCommand
import team.startup.application.domain.application.presentation.dto.OwnerApplicationParty
import team.startup.application.domain.application.presentation.dto.ParticipantQrCommand
import team.startup.application.domain.application.presentation.dto.ParticipantQrResponse
import team.startup.application.domain.application.repository.ManagedParticipantRepository
import team.startup.application.domain.application.service.impl.AdminParticipantGateway
import team.startup.application.domain.application.service.impl.ExpoFeature
import team.startup.application.domain.application.service.impl.FeatureDisabledException
import team.startup.application.domain.application.service.impl.GetAdminParticipantQrServiceImpl
import team.startup.application.domain.application.service.impl.GetParticipantQrServiceImpl
import team.startup.application.domain.application.service.impl.RegistrationGateway
import java.util.UUID

// QR_ADMISSION OFF면 Attendance QR을 부르지 않고 409 FEATURE_DISABLED, ON이면 그대로 QR을 돌려준다.
class ParticipantQrFeatureTests {
    private val expoId = UUID.randomUUID()
    private val gateway = mock(RegistrationGateway::class.java)
    private val repository = mock(ManagedParticipantRepository::class.java)
    private val qr = ParticipantQrResponse(1, "code")
    private val manager =
        mock(PlatformTransactionManager::class.java).also {
            `when`(it.getTransaction(any())).thenReturn(SimpleTransactionStatus())
        }

    init {
        `when`(repository.confirmedRepresentatives(expoId, 1)).thenReturn(listOf(1))
        `when`(repository.qrAvailable(expoId, 1, 1, false)).thenReturn(true)
        `when`(gateway.participantQr(expoId, 1, 1)).thenReturn(qr)
        `when`(gateway.managedParty(expoId, "session"))
            .thenReturn(OwnerApplicationParty(listOf(ManagedOwnerParticipant(1, "Owner", null, true))))
    }

    private fun admin() = GetAdminParticipantQrServiceImpl(gateway, repository, mock(AdminParticipantGateway::class.java), true, manager)

    private fun owner() = GetParticipantQrServiceImpl(gateway, repository, true, manager)

    private fun ownerQr() = owner().execute(ParticipantQrCommand(ManagedParticipantCommand(expoId, "session"), 1))

    private fun disable() {
        doThrow(FeatureDisabledException()).`when`(gateway).requireFeatures(expoId.toString(), ExpoFeature.QR_ADMISSION)
    }

    @Test
    fun `QR admission ON returns the QR unchanged`() {
        assertEquals(qr, admin().execute(expoId, 1))
        assertEquals(qr, ownerQr())
    }

    @Test
    fun `QR admission OFF rejects both QR reads before calling Attendance`() {
        disable()
        assertEquals(ExpoFeature.DISABLED, assertThrows<FeatureDisabledException> { admin().execute(expoId, 1) }.reason)
        assertEquals(ExpoFeature.DISABLED, assertThrows<FeatureDisabledException> { ownerQr() }.reason)
        verify(gateway, never()).participantQr(expoId, 1, 1)
    }

    @Test
    fun `Expo feature lookup failure returns 503 for both QR reads before calling Attendance`() {
        doAnswer { ExpoFeature.unavailable() }.`when`(gateway).requireFeatures(expoId.toString(), ExpoFeature.QR_ADMISSION)
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, assertThrows<ResponseStatusException> { admin().execute(expoId, 1) }.statusCode)
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, assertThrows<ResponseStatusException> { ownerQr() }.statusCode)
        verify(gateway, never()).participantQr(expoId, 1, 1)
    }
}
