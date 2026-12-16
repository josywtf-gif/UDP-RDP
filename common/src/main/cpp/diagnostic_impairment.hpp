#pragma once
#include <cstdint>
namespace diag_impairment {
inline bool drop(int mode,uint16_t seq,uint32_t id,bool key,int parity) {
    return (mode==1 && !parity && seq%100==0) ||
           (mode==2 && !key && id%180==90);
}
inline bool reorder(int mode,uint64_t batch,int count){return mode==3 && batch%16==0 && count>=2;}
inline bool stall(int mode,uint64_t batch){return mode==4 && batch%32==0;}
}
