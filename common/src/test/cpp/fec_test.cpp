#include "../../main/cpp/fec.hpp"
#include <cassert>
#include <random>
#include <iostream>
int main(){
    std::mt19937 rng(12345);
    for(int factor=0;factor<256;factor++){
        rs::Shard input{},out{},expected{};
        for(size_t i=0;i<rs::SHARD;i++){input[i]=uint8_t(rng());out[i]=expected[i]=uint8_t(rng());}
        const size_t n=rs::SHARD-7;
        for(size_t i=0;i<n;i++)expected[i]^=rs::gf().mul(uint8_t(factor),input[i]);
        rs::xorMul(out.data(),input.data(),n,uint8_t(factor));assert(out==expected);
    }
    for(int k=1;k<=rs::MAX_DATA;k++){
        rs::Shard original[rs::MAX_DATA]{},p{},q{};
        for(int i=0;i<k;i++){
            for(auto& x:original[i])x=uint8_t(rng());
            if(i==k-1)for(size_t j=137;j<rs::SHARD;j++)original[i][j]=0;
            rs::accumulate(p,q,original[i].data(),rs::SHARD,i);
        }
        for(int a=0;a<k;a++)for(int b=a;b<k;b++)for(int parity=1;parity<=3;parity++){
            rs::Shard d[rs::MAX_DATA];for(int i=0;i<k;i++)d[i]=original[i];
            unsigned mask=(1u<<k)-1;mask&=~(1u<<a);mask&=~(1u<<b);d[a].fill(0);d[b].fill(0);
            int expected=a==b?1:(parity==3?2:0);
            assert(rs::repair(d,k,mask,parity&1?&p:nullptr,parity&2?&q:nullptr)==expected);
            if(expected)for(int i=0;i<k;i++)assert(d[i]==original[i]);
        }
        if(k>=3){unsigned mask=((1u<<k)-1)&~7u;assert(rs::repair(original,k,mask,&p,&q)==0);}
    }
    for(int k=3;k<=rs::MAX_DATA;k++){
        rs::Shard orig[rs::MAX_DATA]{},p{},q{},r{};
        for(int i=0;i<k;i++){for(auto& x:orig[i])x=uint8_t(rng());rs::accumulate(p,q,orig[i].data(),rs::SHARD,i,&r);}
        for(int a=0;a<k;a++)for(int b=a+1;b<k;b++)for(int c=b+1;c<k;c++){
            rs::Shard d[rs::MAX_DATA];for(int i=0;i<k;i++)d[i]=orig[i];
            unsigned mask=((1u<<k)-1)&~((1u<<a)|(1u<<b)|(1u<<c));
            d[a].fill(0);d[b].fill(0);d[c].fill(0);
            assert(rs::repair(d,k,mask,&p,&q,&r)==3);for(int i=0;i<k;i++)assert(d[i]==orig[i]);
        }
    }
    std::cout<<"Reed-Solomon erasure tests passed\n";
}
