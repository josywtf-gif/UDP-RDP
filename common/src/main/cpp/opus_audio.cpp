#include "opus_audio.hpp"
#include <jni.h>
#include <array>
#include <cstdint>

namespace {
using namespace udprdp::opus_audio;
template<class T> T* fromHandle(jlong h){return reinterpret_cast<T*>(static_cast<intptr_t>(h));}
template<class T> jlong toHandle(T* p){return static_cast<jlong>(reinterpret_cast<intptr_t>(p));}
bool fits(JNIEnv* e,jbyteArray a,jint offset,jsize size){
    return a && offset>=0 && offset<=e->GetArrayLength(a)-size;
}
}

extern "C" JNIEXPORT jlong JNICALL Java_com_udprdp_common_NativeOpus_openEncoderNative(JNIEnv*,jclass){
    return toHandle(openEncoder());
}
extern "C" JNIEXPORT jlong JNICALL Java_com_udprdp_common_NativeOpus_openDecoderNative(JNIEnv*,jclass){
    return toHandle(openDecoder());
}
extern "C" JNIEXPORT jboolean JNICALL Java_com_udprdp_common_NativeOpus_encodeNative(
    JNIEnv* e,jclass,jlong h,jbyteArray pcm,jint pcmOffset,jbyteArray packet,jint packetOffset){
    auto* enc=fromHandle<OpusEncoder>(h);
    if(!enc || !fits(e,pcm,pcmOffset,PCM_BYTES) || !fits(e,packet,packetOffset,PACKET_BYTES))return JNI_FALSE;
    std::array<uint8_t,PCM_BYTES> src{};
    std::array<uint8_t,PACKET_BYTES> dst{};
    e->GetByteArrayRegion(pcm,pcmOffset,PCM_BYTES,reinterpret_cast<jbyte*>(src.data()));
    if(e->ExceptionCheck() || !encode(enc,src.data(),dst.data()))return JNI_FALSE;
    e->SetByteArrayRegion(packet,packetOffset,PACKET_BYTES,reinterpret_cast<const jbyte*>(dst.data()));
    return e->ExceptionCheck()?JNI_FALSE:JNI_TRUE;
}
extern "C" JNIEXPORT jboolean JNICALL Java_com_udprdp_common_NativeOpus_decodeNative(
    JNIEnv* e,jclass,jlong h,jbyteArray packet,jbyteArray pcm){
    auto* dec=fromHandle<OpusDecoder>(h);
    if(!dec || !fits(e,pcm,0,PCM_BYTES) || (packet && !fits(e,packet,0,PACKET_BYTES)))return JNI_FALSE;
    std::array<uint8_t,PACKET_BYTES> src{};
    std::array<uint8_t,PCM_BYTES> dst{};
    if(packet)e->GetByteArrayRegion(packet,0,PACKET_BYTES,reinterpret_cast<jbyte*>(src.data()));
    if(e->ExceptionCheck() || !decode(dec,packet?src.data():nullptr,dst.data()))return JNI_FALSE;
    e->SetByteArrayRegion(pcm,0,PCM_BYTES,reinterpret_cast<const jbyte*>(dst.data()));
    return e->ExceptionCheck()?JNI_FALSE:JNI_TRUE;
}
extern "C" JNIEXPORT void JNICALL Java_com_udprdp_common_NativeOpus_resetDecoderNative(JNIEnv*,jclass,jlong h){
    if(auto* d=fromHandle<OpusDecoder>(h))opus_decoder_ctl(d,OPUS_RESET_STATE);
}
extern "C" JNIEXPORT void JNICALL Java_com_udprdp_common_NativeOpus_closeEncoderNative(JNIEnv*,jclass,jlong h){
    if(auto* enc=fromHandle<OpusEncoder>(h))opus_encoder_destroy(enc);
}
extern "C" JNIEXPORT void JNICALL Java_com_udprdp_common_NativeOpus_closeDecoderNative(JNIEnv*,jclass,jlong h){
    if(auto* dec=fromHandle<OpusDecoder>(h))opus_decoder_destroy(dec);
}
