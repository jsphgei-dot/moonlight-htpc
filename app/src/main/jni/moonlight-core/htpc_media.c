// htpc: sends the phone's microphone and camera to the PC over the encrypted control stream.
//
// moonlight-common-c has no call for a message of our own, and its control stream state is private to ControlStream.c,
// so that file is built as part of this one. That keeps the submodule at the upstream commit.
#include "moonlight-common-c/src/ControlStream.c"

#include <jni.h>
#include <opus.h>
#include <stdlib.h>

// sunshine-htpc's phone_media.h has the same numbers
#define HTPC_PTYPE_SOURCES 0x5510
#define HTPC_PTYPE_MICROPHONE 0x5511
#define HTPC_PTYPE_CAMERA 0x5512

#define HTPC_CHANNEL_MICROPHONE 0x08
#define HTPC_CHANNEL_CAMERA 0x09

// The encrypted header counts its length in 16 bits
#define HTPC_MAX_PAYLOAD (0xFFFF - 64)

#define MIC_SAMPLE_RATE 48000
#define MIC_FRAME_SAMPLES 960
#define MIC_BITRATE 48000

static OpusEncoder* micEncoder;

// sendMessageEnet() does the same for messages up to 256 bytes, and a picture is far bigger.
// Returns false when there is no encrypted Sunshine connection, so a recording never leaves the phone in the clear
static bool sendMediaMessage(unsigned short type, const void* payload, int length, uint8_t channel, uint32_t flags) {
    if (length < 0 || length > HTPC_MAX_PAYLOAD || stopping || peer == NULL || !encryptedControlStream || !IS_SUNSHINE()) {
        return false;
    }

    PNVCTL_ENET_PACKET_HEADER_V2 plain = malloc(sizeof(*plain) + length);
    ENetPacket* packet = enet_packet_create(NULL, sizeof(NVCTL_ENCRYPTED_PACKET_HEADER) + AES_GCM_TAG_LENGTH + sizeof(*plain) + length, flags);
    if (plain == NULL || packet == NULL) {
        free(plain);
        if (packet != NULL) {
            enet_packet_destroy(packet);
        }
        return false;
    }

    plain->type = type;
    plain->payloadLength = (unsigned short)length;
    memcpy(&plain[1], payload, length);

    PNVCTL_ENCRYPTED_PACKET_HEADER header = (PNVCTL_ENCRYPTED_PACKET_HEADER)packet->data;
    header->encryptedHeaderType = 0x0001;
    header->length = (unsigned short)(sizeof(header->seq) + AES_GCM_TAG_LENGTH + sizeof(*plain) + length);

    // The mutex also guards the sequence number and the cipher context, as in sendMessageEnet()
    PltLockMutex(&enetMutex);
    header->seq = currentEnetSequenceNumber++;
    bool sent = encryptControlMessage(header, plain) &&
                enet_peer_send(peer, channel < peer->channelCount ? channel : 0, packet) == 0;
    if (sent) {
        enet_host_service(client, NULL, 0);
    }
    else {
        enet_packet_destroy(packet);
    }
    PltUnlockMutex(&enetMutex);

    free(plain);
    return sent;
}

JNIEXPORT jboolean JNICALL
Java_com_limelight_nvstream_jni_MoonBridge_sendPhoneSources(JNIEnv* env, jclass clazz, jbyte sources) {
    return sendMediaMessage(HTPC_PTYPE_SOURCES, &sources, sizeof(sources), CTRL_CHANNEL_GENERIC, ENET_PACKET_FLAG_RELIABLE);
}

JNIEXPORT jboolean JNICALL
Java_com_limelight_nvstream_jni_MoonBridge_startMicrophoneEncoder(JNIEnv* env, jclass clazz) {
    int err;
    micEncoder = opus_encoder_create(MIC_SAMPLE_RATE, 1, OPUS_APPLICATION_AUDIO, &err);
    if (err != OPUS_OK) {
        micEncoder = NULL;
        return false;
    }
    opus_encoder_ctl(micEncoder, OPUS_SET_BITRATE(MIC_BITRATE));
    return true;
}

JNIEXPORT void JNICALL
Java_com_limelight_nvstream_jni_MoonBridge_stopMicrophoneEncoder(JNIEnv* env, jclass clazz) {
    if (micEncoder != NULL) {
        opus_encoder_destroy(micEncoder);
        micEncoder = NULL;
    }
}

// pcm holds one 20 ms frame. Called only by the thread that started the encoder
JNIEXPORT jboolean JNICALL
Java_com_limelight_nvstream_jni_MoonBridge_sendMicrophoneFrame(JNIEnv* env, jclass clazz, jshortArray pcm) {
    opus_int16 samples[MIC_FRAME_SAMPLES];
    unsigned char encoded[1000];

    if (micEncoder == NULL || (*env)->GetArrayLength(env, pcm) < MIC_FRAME_SAMPLES) {
        return false;
    }
    (*env)->GetShortArrayRegion(env, pcm, 0, MIC_FRAME_SAMPLES, samples);

    int length = opus_encode(micEncoder, samples, MIC_FRAME_SAMPLES, encoded, sizeof(encoded));
    return length > 0 && sendMediaMessage(HTPC_PTYPE_MICROPHONE, encoded, length, HTPC_CHANNEL_MICROPHONE, 0);
}

// The payload is the sensor number of the camera, then one JPEG picture
JNIEXPORT jboolean JNICALL
Java_com_limelight_nvstream_jni_MoonBridge_sendCameraFrame(JNIEnv* env, jclass clazz, jbyte sensor, jbyteArray jpeg, jint length) {
    if (length <= 0 || length >= HTPC_MAX_PAYLOAD || length > (*env)->GetArrayLength(env, jpeg)) {
        return false;
    }

    jbyte* payload = malloc(length + 1);
    if (payload == NULL) {
        return false;
    }
    payload[0] = sensor;
    (*env)->GetByteArrayRegion(env, jpeg, 0, length, payload + 1);
    bool sent = sendMediaMessage(HTPC_PTYPE_CAMERA, payload, length + 1, HTPC_CHANNEL_CAMERA, ENET_PACKET_FLAG_UNRELIABLE_FRAGMENT);
    free(payload);
    return sent;
}
