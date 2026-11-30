#pragma once
#include <array>
#include <cstdint>
#include <cstddef>
#include <cstring>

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
inline void accumulate(Shard& p,Shard& q,const uint8_t* data,size_t n,int i,Shard* r=nullptr){
    const auto& f=gf();
    const auto* t=f.table[i+1];const auto* u=f.table[coefficient(2,i)];
    for(size_t j=0;j<n;j++){p[j]^=data[j];q[j]^=t[data[j]];if(r)(*r)[j]^=u[data[j]];}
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
            const auto* t=f.table[coefficient(rows[a],i)];
            for(size_t j=0;j<SHARD;j++)residual[a][j]^=t[data[i][j]];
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
            const auto* t=f.table[matrix[a][n+b]];
            for(size_t j=0;j<SHARD;j++)data[missing[a]][j]^=t[residual[b][j]];
        }
    }
    return n;
}
}
