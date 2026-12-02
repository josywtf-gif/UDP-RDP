#pragma once
#include <opus.h>
#include <array>
#include <cstdint>
#include <cstddef>

namespace udprdp::opus_audio {
constexpr int FRAMES=240, CHANNELS=2, PCM_BYTES=FRAMES*CHANNELS*2, PACKET_BYTES=100;

inline OpusEncoder* openEncoder(){
    int error=OPUS_OK;
    auto* e=opus_encoder_create(48000,CHANNELS,OPUS_APPLICATION_RESTRICTED_LOWDELAY,&error);
    if(!e)return nullptr;
    if(error!=OPUS_OK || opus_encoder_ctl(e,OPUS_SET_BITRATE(160000))!=OPUS_OK ||
       opus_encoder_ctl(e,OPUS_SET_VBR(0))!=OPUS_OK ||
       opus_encoder_ctl(e,OPUS_SET_COMPLEXITY(5))!=OPUS_OK ||
       opus_encoder_ctl(e,OPUS_SET_DTX(0))!=OPUS_OK){
        opus_encoder_destroy(e);return nullptr;
    }
    return e;
}
inline OpusDecoder* openDecoder(){
    int error=OPUS_OK;
    auto* d=opus_decoder_create(48000,CHANNELS,&error);
    if(error!=OPUS_OK && d){opus_decoder_destroy(d);return nullptr;}
    return d;
}
inline bool encode(OpusEncoder* e,const uint8_t* pcm,uint8_t* packet){
    std::array<opus_int16,FRAMES*CHANNELS> samples{};
    for(std::size_t i=0;i<samples.size();i++){
        const int v=int(pcm[2*i]) | (int(pcm[2*i+1])<<8);
        samples[i]=static_cast<opus_int16>(v>=32768?v-65536:v);
    }
    const int n=opus_encode(e,samples.data(),FRAMES,packet,PACKET_BYTES);
    return n==PACKET_BYTES || (n>0 && n<PACKET_BYTES && opus_packet_pad(packet,n,PACKET_BYTES)==OPUS_OK);
}
inline bool decode(OpusDecoder* d,const uint8_t* packet,uint8_t* pcm){
    if(packet && opus_packet_get_nb_samples(packet,PACKET_BYTES,48000)!=FRAMES)return false;
    std::array<opus_int16,FRAMES*CHANNELS> samples{};
    const int n=opus_decode(d,packet,packet?PACKET_BYTES:0,samples.data(),FRAMES,0);
    if(n!=FRAMES)return false;
    for(std::size_t i=0;i<samples.size();i++){
        const auto v=static_cast<uint16_t>(samples[i]);
        pcm[2*i]=static_cast<uint8_t>(v);pcm[2*i+1]=static_cast<uint8_t>(v>>8);
    }
    return true;
}
}
