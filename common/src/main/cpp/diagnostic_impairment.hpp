#pragma once
#include <cstdint>
#include "local_ltr_series.hpp"
namespace diag_impairment {
inline bool drop(int mode,uint16_t seq,uint32_t id,bool key,int parity) {
    return (mode==1 && !parity && seq%100==0) ||
           (mode==2 && !key && id%180==90);
}
inline bool reorder(int mode,uint64_t batch,int count){return mode==3 && batch%16==0 && count>=2;}
// Exact local-only range proof; no relaxation for real RTP loss or partial AUs.
inline bool exactLocalSeries(uint32_t token,uint32_t before,uint32_t after,int count,
                             uint32_t rxToken,uint32_t previous,uint32_t expected,uint32_t successor){
    return token==rxToken&&previous==before&&successor==after&&
           local_ltr_series::exact(count,previous,expected,successor);
}
inline bool stall(int mode,uint64_t batch){return mode==4 && batch%32==0;}
}
