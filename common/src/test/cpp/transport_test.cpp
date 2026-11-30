#include "../../main/cpp/transport.cpp"
#include <cassert>
#include <iostream>

static void roundTrip(bool tcp){
    Engine rx,tx;
    rx.tcp=tx.tcp=tcp;rx.receiver=true;
    rx.token=tx.token=0xABC123;
    auto* a=reinterpret_cast<sockaddr_in*>(&rx.peer);
    a->sin_family=AF_INET;a->sin_addr.s_addr=htonl(INADDR_LOOPBACK);a->sin_port=0;rx.peerLen=sizeof(*a);
    assert(rx.init());
    sockaddr_in local{};socklen_t n=sizeof(local);
    assert(getsockname(rx.fd,reinterpret_cast<sockaddr*>(&local),&n)==0);
    tx.peer=rx.peer;reinterpret_cast<sockaddr_in*>(&tx.peer)->sin_port=local.sin_port;tx.peerLen=rx.peerLen;
    assert(tx.init());
    std::vector<uint8_t> bytes(40037);for(size_t i=0;i<bytes.size();i++)bytes[i]=uint8_t(i*13+i/11);
    std::unique_ptr<Frame> frame;
    std::thread reader([&]{auto stop=Clock::now()+2s;while(Clock::now()<stop&&!frame)frame=tcp?rx.receiveTcp():rx.receiveUdp();});
    assert(tx.sendFrame(1,KEY|CONFIG,1234567,789,bytes.data(),bytes.size(),12000000));
    reader.join();
    assert(frame);assert(frame->id==1);assert(frame->flags==(KEY|CONFIG|END));
    assert(frame->pts==1234567);assert(frame->enc==789);assert(frame->data==bytes);
}
static void repairTwo(){
    const uint32_t total=rs::SHARD*5+23;
    Pending frame(1,KEY,total,1234,100);
    std::vector<uint8_t> bytes(total);for(size_t i=0;i<bytes.size();i++)bytes[i]=uint8_t(i*31+i/7);
    rs::Shard p{},q{};
    for(int i=0;i<6;i++){
        size_t off=size_t(i)*rs::SHARD,n=std::min(rs::SHARD,bytes.size()-off);
        rs::accumulate(p,q,bytes.data()+off,n,i);
        if(i!=1&&i!=5)frame.add(i,0,bytes.data()+off,n);
    }
    assert(!frame.complete());assert(frame.add(0,2,q.data(),q.size())==0);
    assert(frame.add(0,1,p.data(),p.size())==2);assert(frame.complete());assert(frame.finish().data==bytes);
}
int main(){repairTwo();roundTrip(false);roundTrip(true);std::cout<<"Native UDP and TCP loopback passed\n";}
