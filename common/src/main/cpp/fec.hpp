#pragma once
#include <array>
#include <cstdint>
#include <cstddef>
#include <cstring>
#if defined(__aarch64__)
#include <arm_neon.h>
#endif

// Systematic GF(256) erasure code with up to three independent parity rows.
// Rows 1, x, x^2 for distinct nonzero data columns are invertible for <=3 erasures.
namespace rs {
constexpr size_t SHARD=1280;
constexpr int MAX_DATA=10, MAX_PARITY=3;
using Shard=std::array<uint8_t,SHARD>;
struct Field {
    uint8_t exp[512]{}, log[256]{}, table[256][256]{};
    Field() {
        unsigned x=1;
        for(int i=0;i<255;i++){exp[i]=uint8_t(x);log[x]=uint8_t(i);x<<=1;if(x&256)x^=0x11d;}
        for(int i=255;i<512;i++) exp[i]=exp[i-255];
        for(int a=1;a<256;a++)for(int b=1;b<256;b++)table[a][b]=exp[int(log[a])+log[b]];
    }
    uint8_t mul(uint8_t a,uint8_t b) const {return table[a][b];}
    uint8_t div(uint8_t a,uint8_t b) const {return a&&b?exp[255+int(log[a])-log[b]]:0;}
};
inline const Field& gf(){static const Field f;return f;}
inline uint8_t coefficient(int row,int column){
    uint8_t x=uint8_t(column+1);
    return row==0?1:row==1?x:gf().mul(x,x);
}
// Multiplication by a constant is linear in GF(256). Two 16-byte
// nibble lookup tables replace scattered scalar loads on ARM64.
inline void xorMul(uint8_t* dst,const uint8_t* src,size_t n,uint8_t factor){
    if(!factor)return;
    const auto* table=gf().table[factor];
    size_t i=0;
#if defined(__aarch64__)
    if(factor==1){
        for(;i+16<=n;i+=16)vst1q_u8(dst+i,veorq_u8(vld1q_u8(dst+i),vld1q_u8(src+i)));
    }else{
        uint8_t high[16];for(unsigned j=0;j<16;j++)high[j]=table[j<<4];
        const auto lo=vld1q_u8(table),hi=vld1q_u8(high),mask=vdupq_n_u8(15);
        for(;i+16<=n;i+=16){
            const auto v=vld1q_u8(src+i);
            const auto product=veorq_u8(vqtbl1q_u8(lo,vandq_u8(v,mask)),vqtbl1q_u8(hi,vshrq_n_u8(v,4)));
            vst1q_u8(dst+i,veorq_u8(vld1q_u8(dst+i),product));
        }
    }
#endif
    for(;i<n;i++)dst[i]^=table[src[i]];
}
inline void accumulate(Shard& p,Shard& q,const uint8_t* data,size_t n,int i,Shard* r=nullptr){
    xorMul(p.data(),data,n,1);xorMul(q.data(),data,n,uint8_t(i+1));
    if(r)xorMul(r->data(),data,n,coefficient(2,i));
}
inline int repair(Shard* data,int k,unsigned present,const Shard* p,const Shard* q,const Shard* r=nullptr){
    int missing[MAX_PARITY],rows[MAX_PARITY],n=0,available=0;
    const Shard* parity[MAX_PARITY]={p,q,r};
    for(int i=0;i<k;i++)if(!(present&(1u<<i))){if(n==MAX_PARITY)return 0;missing[n++]=i;}
    if(!n)return 0;
    for(int i=0;i<MAX_PARITY&&available<n;i++)if(parity[i])rows[available++]=i;
    if(available<n)return 0;
    uint8_t matrix[MAX_PARITY][MAX_PARITY*2]{};
    Shard residual[MAX_PARITY]{};
    const auto& f=gf();
    for(int a=0;a<n;a++){
        residual[a]=*parity[rows[a]];
        for(int b=0;b<n;b++)matrix[a][b]=coefficient(rows[a],missing[b]);
        matrix[a][n+a]=1;
        for(int i=0;i<k;i++)if(present&(1u<<i)){
            xorMul(residual[a].data(),data[i].data(),SHARD,coefficient(rows[a],i));
        }
    }
    for(int c=0;c<n;c++){
        int pivot=c;while(pivot<n&&!matrix[pivot][c])pivot++;
        if(pivot==n)return 0;
        if(pivot!=c)for(int j=0;j<2*n;j++){auto v=matrix[c][j];matrix[c][j]=matrix[pivot][j];matrix[pivot][j]=v;}
        uint8_t d=matrix[c][c];
        for(int j=0;j<2*n;j++)matrix[c][j]=f.div(matrix[c][j],d);
        for(int a=0;a<n;a++)if(a!=c){
            uint8_t factor=matrix[a][c];
            for(int j=0;j<2*n;j++)matrix[a][j]^=f.mul(factor,matrix[c][j]);
        }
    }
    for(int a=0;a<n;a++){
        data[missing[a]].fill(0);
        for(int b=0;b<n;b++){
            xorMul(data[missing[a]].data(),residual[b].data(),SHARD,matrix[a][n+b]);
        }
    }
    return n;
}
}
