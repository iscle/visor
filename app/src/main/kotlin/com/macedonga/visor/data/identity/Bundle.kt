package com.macedonga.visor.data.identity

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Base64

/** This moment in UTC, as yyyy-MM-ddTHH:mm:ssZ. */
fun Instant.isoSeconds(): String = ISO_SECONDS_Z.format(atOffset(ZoneOffset.UTC))

private val ISO_SECONDS_Z: DateTimeFormatter =
    DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'")

/** The JSON shape, which is a wire format rather than an internal detail. */
@Serializable
internal class BundleJson(
    @SerialName("private_key_pem") val privateKeyPem: String,
    @SerialName("glasses_address") val glassesAddress: String,
    @SerialName("serial") val serial: String,
    @SerialName("created_at") val createdAt: String,
    @SerialName("provenance") val provenance: String,
    @SerialName("state") val state: String,
    @SerialName("device_public_key") val devicePublicKey: String? = null,
    @SerialName("device_certificate") val deviceCertificate: String? = null,
    @SerialName("device_ec_kdk") val deviceEcKdk: String? = null,
) {
    fun toBundle(): IdentityBundle = IdentityBundle(
        privateKeyPem = Base64.getDecoder().decode(privateKeyPem),
        glassesAddress = glassesAddress,
        serial = serial,
        createdAt = createdAt,
        provenance = provenance,
        state = state,
        devicePublicKey = devicePublicKey?.let { Base64.getDecoder().decode(it) },
        deviceCertificate = deviceCertificate?.let { Base64.getDecoder().decode(it) },
        deviceEcKdk = deviceEcKdk,
    )

    companion object {
        fun of(bundle: IdentityBundle) = BundleJson(
            privateKeyPem = Base64.getEncoder().encodeToString(bundle.privateKeyPem),
            glassesAddress = bundle.glassesAddress,
            serial = bundle.serial,
            createdAt = bundle.createdAt,
            provenance = bundle.provenance,
            state = bundle.state,
            devicePublicKey = bundle.devicePublicKey?.let {
                Base64.getEncoder().encodeToString(it)
            },
            deviceCertificate = bundle.deviceCertificate?.let { Base64.getEncoder().encodeToString(it) },
            deviceEcKdk = bundle.deviceEcKdk,
        )
    }
}

internal val BundleFormat = Json { ignoreUnknownKeys = true }

/** The store's contents: a JSON array of bundles. */
internal fun List<IdentityBundle>.toBundleJson(): String =
    BundleFormat.encodeToString(
        ListSerializer(BundleJson.serializer()),
        this.map(BundleJson::of)
    )

internal fun String.toBundles(): List<IdentityBundle> =
    BundleFormat.decodeFromString(ListSerializer(BundleJson.serializer()), this)
        .map { it.toBundle() }
