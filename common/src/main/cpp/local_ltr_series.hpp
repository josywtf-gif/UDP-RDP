#pragma once
#include <cstdint>
namespace local_ltr_series {
constexpr uint32_t MASK=0xe8;
inline int count(uint32_t flags){
    return (flags&8u)&&!(flags&~MASK)?2+int(flags>>5):0;
}
inline bool exact(int lost,uint32_t previous,uint32_t expected,uint32_t successor){
    return lost>=2&&lost<=9&&expected==previous+1u&&successor-expected==uint32_t(lost);
}
inline bool validFlags(uint32_t flags,bool enabled){
    return !(flags&~19u)||(enabled&&count(flags)!=0);
}
inline bool matches(bool enabled,uint32_t flags,uint32_t previous,uint32_t expected,uint32_t successor){
    return enabled&&exact(count(flags),previous,expected,successor);
}
}
