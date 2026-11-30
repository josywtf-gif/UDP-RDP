#pragma once
#include <array>
#include <cstdint>
#include <cstddef>
#include <cstring>

// Systematic two-parity Reed-Solomon erasure code over GF(2^8).
// Rows are [1,...,1] and [1,2,...,k]; any two missing data columns are invertible.
// Primitive polynomial x^8+x^4+x^3+x^2+1 (0x11d).
namespace rs {
constexpr size_t SHARD=1280;
constexpr int MAX_DATA=10;
using Shard=std::array<uint8_t,SHARD>;
struct Field {
    uint8_t exp[512]{}, log[256]{};
    Field() {
        unsigned x=1;
        for(int i=0;i<255;i++){exp[i]=uint8_t(x);log[x]=uint8_t(i);x<<=1;if(x&256)x^=0x11d;}
        for(int i=255;i<512;i++) exp[i]=exp[i-255];
    }
    uint8_t mul(uint8_t a,uint8_t b) const {return a&&b?exp[int(log[a])+log[b]]:0;}
    uint8_t div(uint8_t a,uint8_t b) const {return a&&b?exp[255+int(log[a])-log[b]]:0;}
};
inline const Field& gf(){static const Field f;return f;}
inline void accumulate(Shard& p,Shard& q,const uint8_t* data,size_t n,int i){
    const auto& f=gf();
    for(size_t j=0;j<n;j++){p[j]^=data[j];q[j]^=f.mul(uint8_t(i+1),data[j]);}
}
// Data storage must be zero-padded. present is a data-only bitmask; parity may be absent.
inline int repair(Shard* data,int k,unsigned present,const Shard* p,const Shard* q){
    int m[2], n=0;
    for(int i=0;i<k;i++) if(!(present&(1u<<i))){if(n==2)return 0;m[n++]=i;}
    if(!n || (!p&&!q) || (n==2&&(!p||!q)))return 0;
    Shard a{},b{};
    if(p)a=*p;if(q)b=*q;
    const auto& f=gf();
    for(int i=0;i<k;i++)if(present&(1u<<i)){
        for(size_t j=0;j<SHARD;j++){
            if(p)a[j]^=data[i][j];
            if(q)b[j]^=f.mul(uint8_t(i+1),data[i][j]);
        }
    }
    if(n==1){
        for(size_t j=0;j<SHARD;j++)data[m[0]][j]=p?a[j]:f.div(b[j],uint8_t(m[0]+1));
    }else{
        const uint8_t c=uint8_t(m[0]+1),d=uint8_t(m[1]+1);
        for(size_t j=0;j<SHARD;j++){
            const uint8_t x=f.div(b[j]^f.mul(d,a[j]),c^d);
            data[m[0]][j]=x;data[m[1]][j]=a[j]^x;
        }
    }
    return n;
}
}
