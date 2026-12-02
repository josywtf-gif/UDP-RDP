#include "opus_audio.hpp"
#include <array>
#include <cmath>
#include <memory>
#include <algorithm>
#include <iostream>

int main(){
    using namespace udprdp::opus_audio;
    std::unique_ptr<OpusEncoder,decltype(&opus_encoder_destroy)> enc(openEncoder(),opus_encoder_destroy);
    std::unique_ptr<OpusDecoder,decltype(&opus_decoder_destroy)> dec(openDecoder(),opus_decoder_destroy);
    if(!enc || !dec)return 1;
    std::array<uint8_t,PCM_BYTES> input{},output{};
    std::array<uint8_t,PACKET_BYTES> packet{};
    bool heard=false;
    for(int block=0;block<40;block++){
        for(int i=0;i<FRAMES;i++){
            const double phase=(block*FRAMES+i)*440.0*6.283185307179586/48000.0;
            const auto v=static_cast<uint16_t>(static_cast<int16_t>(12000.0*std::sin(phase)));
            for(int ch=0;ch<CHANNELS;ch++){
                input[4*i+2*ch]=static_cast<uint8_t>(v);
                input[4*i+2*ch+1]=static_cast<uint8_t>(v>>8);
            }
        }
        if(!encode(enc.get(),input.data(),packet.data()))return 2;
        if(opus_packet_get_nb_samples(packet.data(),PACKET_BYTES,48000)!=FRAMES)return 3;
        if(!decode(dec.get(),block==17?nullptr:packet.data(),output.data()))return 4;
        if(block>5 && std::any_of(output.begin(),output.end(),[](uint8_t v){return v!=0;}))heard=true;
    }
    if(!heard)return 5;
    if(opus_decoder_ctl(dec.get(),OPUS_RESET_STATE)!=OPUS_OK)return 6;
    if(!decode(dec.get(),packet.data(),output.data()))return 7;
    std::cout<<"Opus 5 ms CBR round-trip and PLC passed\n";
    return 0;
}
