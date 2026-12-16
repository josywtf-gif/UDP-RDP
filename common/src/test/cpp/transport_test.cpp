#include "../../main/cpp/transport.cpp"
#include <cassert>
#include <iostream>

static void roundTrip(bool tcp,bool smooth=false,bool discontinuity=false){
    Engine rx,tx;
    rx.tcp=tx.tcp=tcp;rx.smooth=tx.smooth=smooth;rx.receiver=true;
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
    const int flags=KEY|CONFIG|(discontinuity?DISCONTINUITY:0);
    assert(tx.sendFrame(1,flags,1234567,789,bytes.data(),bytes.size(),12000000,3,false));
    reader.join();
    assert(frame);assert(frame->id==1);assert(frame->flags==(flags|END));
    assert(frame->pts==1234567);assert(frame->enc==789);assert(frame->data==bytes);
    assert(frame->firstPacket!=Clock::time_point{}&&frame->firstPacket<=Clock::now());
}
static void explicitSourceRoundTrip(bool tcp){
    Engine rx,tx;
    rx.tcp=tx.tcp=tcp;rx.receiver=true;rx.token=tx.token=123;
    auto* a=reinterpret_cast<sockaddr_in*>(&rx.peer);
    a->sin_family=AF_INET;a->sin_addr.s_addr=htonl(0x7f000002);rx.peerLen=sizeof(*a);
    auto* bindRx=reinterpret_cast<sockaddr_in*>(&rx.localRoute);
    bindRx->sin_family=AF_INET;bindRx->sin_addr.s_addr=htonl(INADDR_LOOPBACK);rx.hasRoute=true;
    assert(rx.init());sockaddr_in local{};socklen_t n=sizeof(local);
    assert(getsockname(rx.fd,reinterpret_cast<sockaddr*>(&local),&n)==0);
    assert(local.sin_addr.s_addr==htonl(INADDR_LOOPBACK));
    auto* target=reinterpret_cast<sockaddr_in*>(&tx.peer);
    *target=local;tx.peerLen=sizeof(*target);
    auto* bindTx=reinterpret_cast<sockaddr_in*>(&tx.localRoute);
    bindTx->sin_family=AF_INET;bindTx->sin_addr.s_addr=htonl(0x7f000002);tx.hasRoute=true;
    assert(tx.init());
    std::vector<uint8_t> bytes(4096,42);std::unique_ptr<Frame> frame;
    std::thread reader([&]{auto stop=Clock::now()+2s;while(Clock::now()<stop&&!frame)frame=tcp?rx.receiveTcp():rx.receiveUdp();});
    assert(tx.sendFrame(1,KEY,1234567,789,bytes.data(),bytes.size(),12000000));
    reader.join();assert(frame&&frame->data==bytes);
    sockaddr_in source{};n=sizeof(source);
    assert(getsockname(tx.fd,reinterpret_cast<sockaddr*>(&source),&n)==0);
    assert(source.sin_addr.s_addr==htonl(0x7f000002));
    Engine rejected;rejected.peer=tx.peer;rejected.peerLen=tx.peerLen;rejected.localRoute=tx.localRoute;
    rejected.hasRoute=true;rejected.routeInterface="udprdp-no-such";
    assert(!rejected.init());
}
static void batchedLargeFrame(){
    Engine rx,tx;rx.receiver=true;rx.token=tx.token=123;
    auto* a=reinterpret_cast<sockaddr_in*>(&rx.peer);
    a->sin_family=AF_INET;a->sin_addr.s_addr=htonl(INADDR_LOOPBACK);a->sin_port=0;rx.peerLen=sizeof(*a);
    assert(rx.init());sockaddr_in local{};socklen_t n=sizeof(local);
    assert(getsockname(rx.fd,reinterpret_cast<sockaddr*>(&local),&n)==0);
    tx.peer=rx.peer;reinterpret_cast<sockaddr_in*>(&tx.peer)->sin_port=local.sin_port;tx.peerLen=rx.peerLen;
    assert(tx.init());
    std::vector<uint8_t> bytes(267730);for(size_t i=0;i<bytes.size();i++)bytes[i]=uint8_t(i*17+i/13);
    std::unique_ptr<Frame> frame;
    std::thread reader([&]{auto stop=Clock::now()+2s;while(Clock::now()<stop&&!frame)frame=rx.receiveUdp();});
    assert(tx.sendFrame(1,KEY|CONFIG,1234567,789,bytes.data(),bytes.size(),12000000));
    reader.join();
    assert(frame&&frame->data==bytes&&rx.losses==0);
    assert(tx.txDatagrams>100&&tx.txCalls<tx.txDatagrams);
    assert(tx.burstPackets==0&&tx.burstBytes==0);
    assert(tx.txPacingRateMbps<=160&&tx.txBatchSize==4);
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
static void reorderedGap(){
    Engine rx;rx.haveExpected=true;rx.expected=10;
    rs::Shard data{};data[0]=42;
    std::vector<uint8_t> two;two.insert(two.end(),data.begin(),data.end());two.insert(two.end(),data.begin(),data.end());
    auto first=std::make_unique<Pending>(10,0,rs::SHARD*2,1000,10,crc32(two.data(),two.size()));
    auto second=std::make_unique<Pending>(11,0,1,2000,10,crc32(data.data(),1));
    first->add(0,0,data.data(),rs::SHARD);
    second->add(0,0,data.data(),1);
    rx.pending.emplace(10,std::move(first));rx.pending.emplace(11,std::move(second));
    assert(!rx.nextFrame());
    rx.gap=Clock::now()-25ms;
    assert(!rx.nextFrame()); // delayed shard still has a chance to arrive
    rx.pending.at(10)->add(1,0,data.data(),rs::SHARD);
    auto a=rx.nextFrame();auto b=rx.nextFrame();
    assert(a&&a->id==10&&b&&b->id==11&&rx.losses==0);
}
static void boundedAssembly(){
    Engine rx;rx.haveExpected=true;rx.expected=10;
    rs::Shard data{};data[0]=42;
    auto first=std::make_unique<Pending>(10,0,rs::SHARD*2,1000,10);
    first->add(0,0,data.data(),rs::SHARD);
    first->first=Clock::now()-75ms;
    auto second=std::make_unique<Pending>(11,0,1,2000,10,crc32(data.data(),1));
    second->add(0,0,data.data(),1);
    rx.pending.emplace(10,std::move(first));rx.pending.emplace(11,std::move(second));
    auto frame=rx.nextFrame();assert(frame&&frame->id==11&&rx.losses==1&&rx.partialExpired==1);
    // Entirely missing frames also expire, rather than blocking the stream.
    auto fourth=std::make_unique<Pending>(13,0,1,3000,10,crc32(data.data(),1));
    fourth->add(0,0,data.data(),1);rx.pending.emplace(13,std::move(fourth));
    rx.gap=Clock::now()-20ms;assert(!rx.nextFrame());
    rx.gap=Clock::now()-60ms;frame=rx.nextFrame();
    assert(frame&&frame->id==13&&rx.losses==2);
}
static void rejectBadCrc(){
    Engine rx;rx.haveExpected=true;rx.expected=1;
    auto p=std::make_unique<Pending>(1,0,1,100,1,0);
    uint8_t b=42;p->add(0,0,&b,1);rx.pending.emplace(1,std::move(p));
    assert(!rx.nextFrame());assert(rx.losses==1&&rx.invalid==1&&rx.crcFailed==1);
}
static void futureIdrPreservesReferences(){
    Engine rx;rx.haveExpected=true;rx.expected=10;
    rs::Shard data{};data[0]=42;
    std::vector<uint8_t> two;two.insert(two.end(),data.begin(),data.end());two.insert(two.end(),data.begin(),data.end());
    auto first=std::make_unique<Pending>(10,0,rs::SHARD*2,1000,10,crc32(two.data(),two.size()));
    auto key=std::make_unique<Pending>(11,KEY,1,2000,10,crc32(data.data(),1));
    first->add(0,0,data.data(),rs::SHARD);
    key->add(0,0,data.data(),1);
    rx.pending.emplace(10,std::move(first));rx.pending.emplace(11,std::move(key));
    assert(!rx.nextFrame());
    rx.pending.at(10)->first=Clock::now()-60ms;
    assert(!rx.nextFrame(false)); // drain any already queued data before expiring
    rx.pending.at(10)->add(1,0,data.data(),rs::SHARD);
    auto a=rx.nextFrame();auto b=rx.nextFrame();
    assert(a&&a->id==10&&b&&b->id==11&&rx.losses==0);
}
static void countEveryMissingId(){
    Engine rx;rx.haveExpected=true;rx.expected=20;
    uint8_t data=7;
    auto p=std::make_unique<Pending>(24,KEY,1,1000,10,crc32(&data,1));
    p->add(0,0,&data,1);rx.pending.emplace(24,std::move(p));
    assert(!rx.nextFrame());
    rx.gap=Clock::now()-60ms;
    auto f=rx.nextFrame();
    assert(f&&f->id==24&&rx.losses==4&&rx.missingSkipped==4);
}
// Exercise the real ingest path, not only manually constructed Pending objects.
static void ingestSingle(Engine& rx,uint32_t id,uint8_t value,uint16_t sequence=0){
    std::array<uint8_t,HEADER+1> p{};
    p[0]=0x80;p[1]=96|128;p16(p.data()+2,sequence);p32(p.data()+8,rx.token);
    p32(p.data()+12,id);p32(p.data()+16,1);p64(p.data()+20,uint64_t(id)*1000);
    p32(p.data()+36,crc32(&value,1));p[HEADER]=value;
    rx.ingest(p.data(),p.size());
}
// Model the two beta.343 gaps using packet ages, independent of host scheduling.
static void isolatedDeltaTail(){
    constexpr uint32_t id=11138;
    std::vector<uint8_t> bytes(3*rs::SHARD);
    for(size_t i=0;i<bytes.size();i++)bytes[i]=uint8_t(i*13+i/11);
    const auto checksum=crc32(bytes.data(),bytes.size());
    auto packet=[&](Engine& rx,int index,int parity=0,const uint8_t* payload=nullptr){
        std::array<uint8_t,HEADER+rs::SHARD> p{};
        p[0]=0x80;p[1]=96;p16(p.data()+2,uint16_t(index+3*parity));p32(p.data()+8,rx.token);
        p32(p.data()+12,id);p32(p.data()+16,bytes.size());p64(p.data()+20,1000000);
        p16(p.data()+32,index);p[35]=parity;p32(p.data()+36,checksum);
        memcpy(p.data()+HEADER,payload?payload:bytes.data()+index*rs::SHARD,rs::SHARD);
        rx.ingest(p.data(),p.size());
    };
    auto start=[&](Engine& rx){
        rx.receiver=true;rx.ltrExtended=true;rx.token=123;
        rx.cadenceSamples=rx.assemblySamples=20;rx.rxCadenceUs=16667;rx.assemblyEwmaUs=5000;
        rx.lastDeliveredId=id-1;rx.lastDeliveredPts=983333;
        packet(rx,0);
        auto& f=*rx.pending.at(id);
        f.first=f.last=f.lastProgress=Clock::now()-60ms; // normal limit 55 ms
    };
    for(bool fec:{false,true}){
        Engine rx;start(rx);
        assert(!rx.nextFrame()&&rx.losses==0&&rx.expected==id);
        rx.pending.at(id)->first=Clock::now()-96ms;
        packet(rx,0); // duplicate cannot complete or restart the deadline
        if(fec){
            rs::Shard p{},q{};
            for(int i=0;i<3;i++)rs::accumulate(p,q,bytes.data()+i*rs::SHARD,rs::SHARD,i);
            packet(rx,0,2,q.data());packet(rx,0,1,p.data());
        }else{packet(rx,2);packet(rx,1);}
        auto f=rx.nextFrame();
        assert(f&&f->id==id&&f->data==bytes&&rx.losses==0&&rx.partialExpired==0);
        assert(rx.repaired==(fec?2:0)&&rx.crcFailed==0&&rx.tailWaitMs==0);
        ingestSingle(rx,id+1,7);
        assert(rx.pending.at(id+1)->tailAfter==0ms);
        auto next=rx.nextFrame();assert(next&&next->id==id+1);
    }
    {
        Engine rx;start(rx);packet(rx,1);
        auto& f=*rx.pending.at(id);
        f.last=f.lastProgress=f.first;
        assert(!rx.nextFrame()&&rx.losses==0&&f.tailAfter==55ms);
        rx.memoryPressure=true;
        assert(!rx.nextFrame()&&rx.losses==1&&rx.missingShards==1);
    }
    // At most the smaller of the measured cap and 101 ms, even on a busy socket.
    for(int cadence:{14000,16667,20000}){
        Engine rx;start(rx);rx.rxCadenceUs=cadence;
        const auto limit=cadence==14000?85ms:101ms;
        assert(rx.tailLimit()==limit);
        assert(!rx.nextFrame()&&rx.losses==0);
        packet(rx,1);
        rx.pending.at(id)->first=Clock::now()-limit-2ms;
        packet(rx,2);
        assert(!rx.nextFrame(false)&&rx.losses==0);
        assert(!rx.nextFrame(true,true)&&rx.losses==1&&rx.partialExpired==1);
        assert(rx.missingShards==1&&rx.tailWaitMs>=(limit-55ms).count());
        packet(rx,2);
        assert(rx.lateSkippedPackets==1&&rx.pending.empty()&&rx.expected==id+1);
    }
    {
        Engine rx;start(rx);assert(!rx.nextFrame());
        rs::Shard bad{};packet(rx,1,0,bad.data());packet(rx,2);
        assert(!rx.nextFrame()&&rx.losses==1&&rx.crcFailed==1&&rx.tailWaitMs>=5);
    }
    {
        Engine rx;start(rx);assert(!rx.nextFrame());
        ingestSingle(rx,id+1,11);
        assert(!rx.nextFrame(false)&&rx.losses==0);
        auto next=rx.nextFrame();
        assert(next&&next->id==id+1&&rx.losses==1&&rx.tailWaitMs>=5);
    }
    auto unchanged=[&](auto setup,int fps=60){
        Engine rx(fps);start(rx);setup(rx);
        rx.nextFrame();
        assert(rx.partialExpired==1&&rx.tailWaitMs==0);
    };
    unchanged([](Engine&){},30);
    unchanged([](Engine& rx){rx.smooth=true;});
    unchanged([](Engine& rx){rx.ltrExtended=false;});
    unchanged([](Engine& rx){rx.rxCadenceUs=25000;});
    unchanged([](Engine& rx){rx.memoryPressure=true;});
    unchanged([&](Engine& rx){ingestSingle(rx,id+1,11);});
    unchanged([&](Engine& rx){rx.pending.at(id)->flags=8;}); // local series
    {
        Engine rx;start(rx);
        auto& f=*rx.pending.at(id);
        f.flags=KEY;assert(!rx.canWaitForTail(f));
        f.flags=0;f.total=LARGE_DELTA_BYTES;assert(!rx.canWaitForTail(f));
    }
    // At 2:22 six missing shards and ready successors must keep the original deadline.
    Engine rx;start(rx);rx.pending.clear();rx.expected=8206;rx.lastDeliveredId=8205;
    auto f=rx.acquirePending(8206,0,7*rs::SHARD,1000000,0,0);
    f->add(0,0,bytes.data(),rs::SHARD);
    f->first=f->last=f->lastProgress=Clock::now()-60ms;
    rx.pending.emplace(8206,std::move(f));
    assert(!rx.canWaitForTail(*rx.pending.at(8206)));
    for(int i=8207;i<=8209;i++)ingestSingle(rx,i,42);
    auto next=rx.nextFrame();
    assert(next&&next->id==8207&&rx.losses==1&&rx.missingShards==6&&rx.tailWaitMs==0);
}
static void wideGapKeepsCompleteSuccessors(){
    Engine rx;rx.haveExpected=true;rx.expected=10;rx.token=123;
    for(uint32_t id=11;id<=20;id++){
        ingestSingle(rx,id,uint8_t(id));
        assert(!rx.nextFrame(false));
    }
    assert(rx.pending.size()==10&&rx.losses==0);
    rx.gap=Clock::now()-60ms;
    for(uint32_t id=11;id<=20;id++){
        auto f=rx.nextFrame();assert(f&&f->id==id&&f->data[0]==id);
    }
    assert(rx.losses==1&&rx.missingSkipped==1&&rx.windowSkipped==0);
}
static void boundedPressureKeepsSuccessors(){
    Engine rx;rx.haveExpected=true;rx.expected=100;rx.token=123;
    auto first=std::make_unique<Pending>(100,KEY,rs::SHARD*2,1000,10);
    rx.pending.emplace(100,std::move(first));
    for(uint32_t id=101;id<100+MAX_PENDING_FRAMES;id++){
        ingestSingle(rx,id,uint8_t(id));
        auto f=rx.nextFrame(false);
        if(id==100+MAX_PENDING_FRAMES-1)assert(f&&f->id==101);
        else assert(!f);
    }
    assert(rx.losses==1&&rx.windowSkipped==1&&rx.partialExpired==0);
    for(uint32_t id=102;id<100+MAX_PENDING_FRAMES;id++){
        auto f=rx.nextFrame(false);assert(f&&f->id==id);
    }
    assert(rx.pending.empty());
}
static void queuedDatagramGraceIsBounded(){
    Engine rx;rx.haveExpected=true;rx.expected=10;rx.token=123;
    ingestSingle(rx,11,11);
    rx.gap=Clock::now()-51ms;
    assert(!rx.nextFrame(true,true));
    rx.gap=Clock::now()-70ms;
    auto f=rx.nextFrame(true,true);
    assert(f&&f->id==11&&rx.losses==1&&rx.missingSkipped==1);
}
static void missingDeadlineUsesOldestSuccessor(){
    Engine rx;rx.haveExpected=true;rx.expected=10;rx.token=123;
    ingestSingle(rx,14,14);
    const auto old=Clock::now()-75ms;
    rx.pending.at(14)->first=old;
    rx.pending.at(14)->last=old;
    rx.pending.at(14)->lastProgress=old;
    ingestSingle(rx,12,12);
    ingestSingle(rx,10,10);
    auto a=rx.nextFrame(false);
    assert(a&&a->id==10&&rx.losses==0);
    // The nearest successor 12 is fresh, but 14 already proved the hole.
    // The drain pass must preserve the evidence without expiring the hole.
    assert(!rx.nextFrame(false));
    assert(rx.gap==old&&rx.losses==0);
    // Even including queued-datagram grace, the original deadline expired.
    auto b=rx.nextFrame(true,true);
    assert(b&&b->id==12&&b->data[0]==12&&rx.losses==1);
    auto c=rx.nextFrame(true,true);
    assert(c&&c->id==14&&c->data[0]==14&&rx.losses==2);
    assert(rx.missingSkipped==2&&rx.pending.empty());
}
static void gapAgeAcrossIdWrap(){
    Engine rx;rx.haveExpected=true;rx.expected=0xfffffffeu;rx.token=123;
    ingestSingle(rx,0u,42);
    const auto old=Clock::now()-75ms;
    rx.pending.at(0u)->first=old;
    rx.pending.at(0u)->last=old;
    rx.pending.at(0u)->lastProgress=old;
    ingestSingle(rx,0xffffffffu,41);
    assert(!rx.nextFrame(false)&&rx.gap==old);
    auto a=rx.nextFrame(true,true);auto b=rx.nextFrame();
    assert(a&&a->id==0xffffffffu&&b&&b->id==0u&&rx.losses==1);
}
static void reorderAcrossIdWrap(){
    Engine rx;rx.haveExpected=true;rx.expected=0xfffffffeu;rx.token=123;
    ingestSingle(rx,0u,42);
    ingestSingle(rx,0xffffffffu,41);
    assert(!rx.nextFrame(false));
    rx.gap=Clock::now()-60ms;
    auto a=rx.nextFrame();auto b=rx.nextFrame();
    assert(a&&a->id==0xffffffffu&&b&&b->id==0u&&rx.losses==1);
}
static void batchPreservesEveryFrame(){
    Engine rx,tx;rx.receiver=true;rx.token=tx.token=123;
    auto* a=reinterpret_cast<sockaddr_in*>(&rx.peer);
    a->sin_family=AF_INET;a->sin_addr.s_addr=htonl(INADDR_LOOPBACK);rx.peerLen=sizeof(*a);
    assert(rx.init());
    sockaddr_in local{};socklen_t n=sizeof(local);
    assert(getsockname(rx.fd,reinterpret_cast<sockaddr*>(&local),&n)==0);
    tx.peer=rx.peer;reinterpret_cast<sockaddr_in*>(&tx.peer)->sin_port=local.sin_port;tx.peerLen=rx.peerLen;
    assert(tx.init());
    for(uint32_t i=1;i<=8;i++){
        uint8_t value=uint8_t(i);
        assert(tx.sendFrame(i,0,i*1000,10,&value,1,12000000));
    }
    for(uint32_t i=1;i<=8;i++){
        std::unique_ptr<Frame> f;auto stop=Clock::now()+500ms;
        while(!f&&Clock::now()<stop)f=rx.receiveUdp();
        assert(f&&f->id==i&&f->data[0]==i);
    }
    assert(rx.losses==0&&rx.invalid==0&&rx.receiveBuffer>0);
}
static void lateWholeFrameWithinRecoveryWindow(){
    Engine rx;rx.haveExpected=true;rx.expected=10;rx.token=123;
    ingestSingle(rx,11,11);
    rx.gap=Clock::now()-35ms;
    assert(!rx.nextFrame()); // old 30 ms rule falsely lost frame 10
    ingestSingle(rx,10,10);
    auto a=rx.nextFrame();auto b=rx.nextFrame();
    assert(a&&a->id==10&&b&&b->id==11&&rx.losses==0);
}
static void burstDebtSurvivesFrameBoundary(){
    Engine tx;
    tx.burstBytes=4000;tx.burstPackets=3;tx.burstRate=24000000;
    auto before=Clock::now();tx.finishBurst();
    assert(tx.burstBytes==0&&tx.burstPackets==0);
    assert(tx.nextPacketBurst>=before+1ms);
    auto debt=tx.nextPacketBurst;tx.finishBurst();
    assert(tx.nextPacketBurst==debt);
}
static void lateSkippedEvidence(){
    Engine rx;rx.haveExpected=true;rx.expected=10;rx.token=123;
    ingestSingle(rx,12,12,65535);
    rx.gap=Clock::now()-60ms;
    auto f=rx.nextFrame();assert(f&&f->id==12&&rx.firstSkip==10&&rx.lastSkip==11&&rx.maxSkip==2);
    ingestSingle(rx,10,10,0);
    ingestSingle(rx,10,10,1);
    ingestSingle(rx,12,12,2); // tail of a delivered frame is not a skipped ID
    assert(rx.lateSkippedPackets==2&&rx.lateSkippedFrames==1&&rx.seqHoles==0);
    ingestSingle(rx,13,13,5);
    assert(rx.seqHoles==2);
    ingestSingle(rx,13,13,4);assert(rx.seqBack==1);
}
static void confirmedBlackoutShortensOnlyMissingWait(){
    Engine rx;rx.haveExpected=true;rx.expected=10;rx.token=123;
    rx.observePacket(10,100,1000000);
    rx.observePacket(30,100,1170000);
    assert(rx.lastBlackout!=Clock::time_point{});
    ingestSingle(rx,12,12,31);
    assert(!rx.nextFrame());
    rx.lastBlackout=Clock::now()-15ms;rx.gap=rx.lastBlackout;
    assert(!rx.nextFrame(true,true)); // queued datagrams still have 8 ms grace
    rx.lastBlackout=Clock::now()-25ms;rx.gap=rx.lastBlackout;
    auto f=rx.nextFrame();assert(f&&f->id==12&&rx.losses==2);
}
static void pacingChargesElapsedWork(){
    Engine tx;tx.burstBytes=4000;tx.burstPackets=3;tx.burstRate=24000000;
    tx.burstStarted=Clock::now()-10ms;
    tx.finishBurst();assert(tx.nextPacketBurst<Clock::now());
}
static void adaptiveRecoveryDeadlineBounds(){
    Engine rx;
    auto now=Clock::now();
    assert(rx.recoveryWait(false,true,now)==50ms);
    rx.assemblySamples=12;rx.assemblyEwmaUs=1000;
    assert(rx.recoveryWait(false,true,now)==37ms);
    rx.recentLate=now;
    assert(rx.recoveryWait(false,true,now)==57ms);
    rx.assemblyEwmaUs=80000;
    assert(rx.recoveryWait(false,true,now)==85ms);
    assert(rx.recoveryWait(false,false,now)==105ms);
    assert(rx.recoveryWait(true,false,now)==140ms);
}
static void partialProgressDoesNotExtendForever(){
    Engine rx;rx.assemblySamples=20;rx.assemblyEwmaUs=1000;
    auto now=Clock::now();
    Pending large(1,0,rs::SHARD*150,1000,10);
    large.first=now-75ms;large.lastProgress=now-2ms;
    assert(rx.partialWait(large,now)==95ms);
    rx.assemblySamples=0;
    assert(rx.partialWait(large,now)==95ms);
    rx.assemblySamples=20;
    large.lastProgress=now-15ms;
    assert(rx.partialWait(large,now)==70ms);
    rx.assemblyEwmaUs=80000;large.lastProgress=now-1ms;
    assert(rx.partialWait(large,now)==105ms);
    Pending key(2,KEY,rs::SHARD*150,2000,10);
    key.first=now-145ms;key.lastProgress=now-1ms;
    assert(rx.partialWait(key,now)==140ms);
}
static void adaptivePacingRoundTrip(){
    Engine rx,tx;rx.receiver=true;rx.token=tx.token=0xABC123;
    auto* a=reinterpret_cast<sockaddr_in*>(&rx.peer);
    a->sin_family=AF_INET;a->sin_addr.s_addr=htonl(INADDR_LOOPBACK);a->sin_port=0;rx.peerLen=sizeof(*a);
    assert(rx.init());
    sockaddr_in local{};socklen_t n=sizeof(local);
    assert(getsockname(rx.fd,reinterpret_cast<sockaddr*>(&local),&n)==0);
    tx.peer=rx.peer;reinterpret_cast<sockaddr_in*>(&tx.peer)->sin_port=local.sin_port;tx.peerLen=rx.peerLen;
    assert(tx.init());
    std::vector<uint8_t> bytes(40037);for(size_t i=0;i<bytes.size();i++)bytes[i]=uint8_t(i*13+i/11);
    std::vector<Frame> frames;
    std::thread reader([&]{auto stop=Clock::now()+2s;while(Clock::now()<stop&&frames.size()<8)if(auto f=rx.receiveUdp())frames.push_back(std::move(*f));});
    assert(tx.sendFrame(1,KEY|CONFIG,1000000,789,bytes.data(),bytes.size(),12000000,3,true));
    // Congested links pace IDRs with small batches, just like delta frames.
    assert(tx.txBatchSize==4&&tx.txSmoothFrames==1&&tx.txFastFrames==0);
    assert(tx.sendFrame(2,0,1016667,789,bytes.data(),bytes.size(),12000000,2,true));
    assert(tx.txBatchSize==4&&tx.txSmoothFrames==2&&tx.txFastFrames==0);
    assert(tx.sendFrame(3,0,1033334,789,bytes.data(),bytes.size(),12000000,2,false));
    assert(tx.txBatchSize==4&&tx.txFastFrames==1&&tx.txSmoothFrames==2);
    assert(tx.txPacingRateMbps<=120);
    // Clean links retain the fast IDR path.
    assert(tx.sendFrame(4,KEY|CONFIG,1050001,789,bytes.data(),bytes.size(),12000000,3,false));
    assert(tx.txBatchSize==4&&tx.txFastFrames==2&&tx.txSmoothFrames==2);
    // Four consecutive 30 fps intervals move the EWMA onto the film path.
    for(uint32_t id=5;id<=8;id++)
        assert(tx.sendFrame(id,0,1050001+(id-4)*33333,789,bytes.data(),bytes.size(),12000000,2,false));
    assert(tx.txBatchSize==4&&tx.txSmoothFrames>=3);
    reader.join();
    assert(frames.size()==8&&rx.losses==0);
    for(size_t i=0;i<frames.size();i++)assert(frames[i].id==i+1&&frames[i].data==bytes);
}
static void compactSingleShardParity(){
    Engine rx;rx.token=123;
    std::array<uint8_t,HEADER+500> p{};
    p[0]=0x80;p[1]=96;p32(p.data()+8,rx.token);p32(p.data()+12,1);
    p32(p.data()+16,500);p64(p.data()+20,1000);p[35]=1;
    for(size_t i=HEADER;i<p.size();i++)p[i]=uint8_t(i*7);
    p32(p.data()+36,crc32(p.data()+HEADER,500));
    rx.ingest(p.data(),p.size());
    auto f=rx.nextFrame();
    assert(f&&f->data.size()==500&&rx.repaired==1&&rx.invalid==0);
    assert(std::equal(f->data.begin(),f->data.end(),p.begin()+HEADER));
    assert(parityBytes(rs::SHARD*10+123,10)==123);
    assert(parityBytes(rs::SHARD*10+123,0)==rs::SHARD);
}
static void fastVerifiedKeyRecovery(){
    Engine rx;rx.haveExpected=true;rx.expected=10;rx.token=123;
    ingestSingle(rx,11,11);
    uint8_t value=42;
    auto key=std::make_unique<Pending>(12,KEY,1,2000,10,crc32(&value,1));
    key->first=Clock::now()-30ms;const auto first=key->first;
    key->add(0,0,&value,1);rx.pending.emplace(12,std::move(key));
    rx.gap=Clock::now()-25ms;
    assert(!rx.nextFrame(false));
    assert(!rx.nextFrame(true,true)); // queued datagrams deserve grace
    rx.gap=Clock::now()-35ms;
    auto f=rx.nextFrame();
    assert(f&&f->id==12&&rx.losses==1&&rx.fastRecovery==1&&rx.dependencyDiscard==1);
    assert(f->firstPacket==first&&f->data[0]==value);
}
static void highCadenceBacklogDeadline(){
    Engine rx;rx.haveExpected=true;rx.expected=10;rx.token=123;
    rx.cadenceSamples=20;rx.rxCadenceUs=16667;
    for(uint32_t id=11;id<=13;id++)ingestSingle(rx,id,uint8_t(id));
    rx.gap=Clock::now()-35ms;assert(!rx.nextFrame());
    rx.gap=Clock::now()-47ms;
    auto f=rx.nextFrame();
    assert(f&&f->id==11&&rx.losses==1);
}
static void reusedAssemblyClearsParityAndPadding(){
    Engine rx;rx.token=123;
    ingestSingle(rx,1,77);auto f=rx.nextFrame();assert(f&&f->data[0]==77);
    assert(rx.freePending.size()==1);auto* storage=rx.freePending.back().get();
    rx.recycleFrame(std::move(f));ingestSingle(rx,2,42);
    assert(rx.pending.at(2).get()==storage);f=rx.nextFrame();assert(f&&f->data[0]==42);
    auto a=rx.acquirePending(3,KEY,rs::SHARD+7,3000,10,0);
    std::vector<uint8_t> bytes(rs::SHARD+7,0x71);rs::Shard p{},q{};
    rs::accumulate(p,q,bytes.data(),rs::SHARD,0);rs::accumulate(p,q,bytes.data()+rs::SHARD,7,1);
    a->add(0,0,bytes.data(),rs::SHARD);assert(a->add(0,1,p.data(),p.size())==1);assert(a->finish().data==bytes);
    rx.pending.emplace(3,std::move(a));rx.retirePending(rx.pending.begin());
    a=rx.acquirePending(4,KEY,7,4000,10,0);uint8_t small[7]={1,2,3,4,5,6,7};
    assert(a->add(0,1,small,7)==1);assert(a->finish().data==std::vector<uint8_t>(small,small+7));
    assert(rx.cachedPendingBytes<=Engine::CACHE_BYTES);
}
static void fourSuccessorsBoundRecovery(){
    Engine rx;rx.haveExpected=true;rx.expected=10;rx.token=123;rx.cadenceSamples=20;rx.rxCadenceUs=16667;
    for(uint32_t id=11;id<=14;id++)ingestSingle(rx,id,uint8_t(id));
    rx.gap=Clock::now()-38ms;assert(!rx.nextFrame());
    rx.gap=Clock::now()-42ms;auto f=rx.nextFrame();assert(f&&f->id==11&&rx.losses==1);
}
static void explicitSendDeadlineIncludesPacingDebt(){
    Engine tx;tx.token=123;
    auto* a=reinterpret_cast<sockaddr_in*>(&tx.peer);
    a->sin_family=AF_INET;a->sin_addr.s_addr=htonl(INADDR_LOOPBACK);a->sin_port=htons(50001);tx.peerLen=sizeof(*a);
    assert(tx.init());
    tx.nextPacketBurst=Clock::now()+30ms;
    uint8_t b=1;
    assert(!tx.sendFrame(1,0,1000,0,&b,1,12000000,2,false,2000));
    assert(tx.txDatagrams==0);
}
static void cancellationStopsTransport(){
    Engine e;e.cancelled.store(true);uint8_t b=1;
    assert(!e.sendFrame(1,KEY,1,0,&b,1,8000000));
    assert(!e.receiveUdp());assert(!e.receiveTcp());
}
static void pendingMemoryBound(){
    Engine rx;rx.token=123;
    std::array<uint8_t,HEADER+rs::SHARD> packet{};
    packet[0]=0x80;packet[1]=96;p32(packet.data()+8,rx.token);
    p32(packet.data()+16,uint32_t(MAX_FRAME));p64(packet.data()+20,1000);
    packet[34]=KEY;
    for(uint32_t id=1;id<=32;id++){
        p32(packet.data()+12,id);p16(packet.data()+2,uint16_t(id));
        rx.ingest(packet.data(),packet.size());
    }
    size_t bytes=0;
    for(const auto& item:rx.pending)bytes+=item.second->reservedBytes();
    assert(bytes<=MAX_PENDING_BYTES&&rx.pending.size()<=MAX_PENDING_FRAMES);
    assert(rx.memoryPressure);
    const auto before=rx.expected;rx.nextFrame();
    assert(rx.expected!=before&&rx.losses>0);
}
static void threeParityRoundTrip(){
    Engine rx,tx;rx.receiver=true;rx.token=tx.token=123;
    auto* a=reinterpret_cast<sockaddr_in*>(&rx.peer);
    a->sin_family=AF_INET;a->sin_addr.s_addr=htonl(INADDR_LOOPBACK);a->sin_port=0;rx.peerLen=sizeof(*a);
    assert(rx.init());sockaddr_in local{};socklen_t n=sizeof(local);
    assert(getsockname(rx.fd,reinterpret_cast<sockaddr*>(&local),&n)==0);
    tx.peer=rx.peer;reinterpret_cast<sockaddr_in*>(&tx.peer)->sin_port=local.sin_port;tx.peerLen=rx.peerLen;
    assert(tx.init());
    std::vector<uint8_t> data(75031);
    for(size_t i=0;i<data.size();i++)data[i]=uint8_t(i*7+i/5);
    std::unique_ptr<Frame> frame;
    std::thread reader([&]{auto stop=Clock::now()+2s;while(Clock::now()<stop&&!frame)frame=rx.receiveUdp();});
    assert(tx.sendFrame(1,0,1234567,789,data.data(),data.size(),12000000,3,false));
    reader.join();
    assert(frame&&frame->data==data&&rx.losses==0);
    const int count=int((data.size()+rs::SHARD-1)/rs::SHARD);
    assert(tx.txDatagrams==count+3*((count+9)/10));
}
static uint32_t referenceCrc(const uint8_t* data,size_t n){
    uint32_t c=0xffffffffu;
    for(size_t i=0;i<n;i++){
        c^=data[i];
        for(int bit=0;bit<8;bit++)c=(c>>1)^((c&1)?0xedb88320u:0);
    }
    return c^0xffffffffu;
}
static void crcMatchesIeeeAndUnalignedInputs(){
    const uint8_t known[]={'1','2','3','4','5','6','7','8','9'};
    assert(crc32(known,sizeof(known))==0xcbf43926u);
    std::vector<uint8_t> data(262160);
    uint32_t seed=0x9e3779b9u;
    for(auto& v:data){seed=seed*1664525u+1013904223u;v=uint8_t(seed>>24);}
    for(size_t offset=0;offset<8;offset++){
        for(size_t n=0;n<40;n++)assert(crc32(data.data()+offset,n)==referenceCrc(data.data()+offset,n));
        for(size_t n:{size_t(1280),size_t(65537),size_t(262144)})
            assert(crc32(data.data()+offset,n)==referenceCrc(data.data()+offset,n));
    }
}
static void explicitDiscontinuityResumesWithoutWaitingForOldReferences(){
    Engine rx;rx.haveExpected=true;rx.expected=10;rx.token=123;
    ingestSingle(rx,11,11);
    uint8_t value=42;
    auto key=std::make_unique<Pending>(12,KEY|DISCONTINUITY,1,2000,10,crc32(&value,1));
    key->add(0,0,&value,1);rx.pending.emplace(12,std::move(key));
    rx.gap=Clock::now()-2ms;
    assert(!rx.nextFrame(false));
    assert(!rx.nextFrame(true,true));
    auto f=rx.nextFrame(true,false);
    assert(f&&f->id==12&&f->data[0]==value);
    assert(rx.losses==1&&rx.fastRecovery==1&&rx.dependencyDiscard==1);
}
static void highCadenceBudgetReservesTimeForDecode(){
    Engine rx;auto now=Clock::now();
    rx.assemblySamples=20;rx.assemblyEwmaUs=80000;
    rx.cadenceSamples=11;rx.rxCadenceUs=8333;
    assert(rx.recoveryWait(false,false,now)==105ms);
    rx.cadenceSamples=12;
    assert(rx.recoveryWait(false,false,now)==85ms);
    assert(rx.recoveryWait(true,false,now)==140ms);
    rx.rxCadenceUs=16667;
    assert(rx.recoveryWait(false,false,now)==101ms);
    rx.rxCadenceUs=33333;
    assert(rx.recoveryWait(false,false,now)==105ms);
}
static void largeDeltaBudgetRoundTrip(){
    assert(udpSendCapUs(false,LARGE_DELTA_BYTES-1)==45000);
    assert(udpSendCapUs(false,LARGE_DELTA_BYTES)==90000);
    assert(udpSendCapUs(true,LARGE_DELTA_BYTES)==120000);
    Engine rx,tx;rx.receiver=true;rx.token=tx.token=123;
    auto* a=reinterpret_cast<sockaddr_in*>(&rx.peer);
    a->sin_family=AF_INET;a->sin_addr.s_addr=htonl(INADDR_LOOPBACK);rx.peerLen=sizeof(*a);
    assert(rx.init());sockaddr_in local{};socklen_t n=sizeof(local);
    assert(getsockname(rx.fd,reinterpret_cast<sockaddr*>(&local),&n)==0);
    tx.peer=rx.peer;reinterpret_cast<sockaddr_in*>(&tx.peer)->sin_port=local.sin_port;tx.peerLen=rx.peerLen;
    assert(tx.init());
    std::vector<uint8_t> large(360000,42),small(4096,17),queued(80000,43);std::vector<Frame> frames;
    std::thread reader([&]{auto stop=Clock::now()+2s;while(Clock::now()<stop&&frames.size()<4)if(auto f=rx.receiveUdp())frames.push_back(std::move(*f));});
    assert(tx.sendFrame(1,KEY,1000000,0,small.data(),small.size(),12000000,2,false));
    assert(tx.sendFrame(2,0,1016667,0,large.data(),large.size(),12000000,2,false,90000));
    assert(tx.sendFrame(3,0,1033334,0,small.data(),small.size(),12000000,2,false));
    const auto window=std::chrono::duration_cast<std::chrono::nanoseconds>((Clock::now()+100ms).time_since_epoch()).count();
    assert(tx.sendFrame(4,0,1050001,0,queued.data(),queued.size(),12000000,2,false,45000,window));
    assert(tx.txNormalDeltaMaxMbps>=70&&tx.txNormalDeltaMaxMbps<=80);
    reader.join();assert(frames.size()==4&&frames[1].data==large&&frames[2].data==small&&frames[3].data==queued&&rx.losses==0);
}
#ifdef UDPRDP_DIAGNOSTIC
static void pframeDiagnosticRoundTrip(){
    assert(pframeExperiment(3,false,false,false,false,128*1024,10000000,true)==3);
    assert(pframeExperiment(3,true,false,false,false,128*1024,10000000,true)==-1);
    assert(pframeExperiment(3,false,true,false,false,128*1024,10000000,true)==-1);
    assert(pframeExperiment(3,false,false,true,false,128*1024,10000000,true)==-1);
    assert(pframeExperiment(3,false,false,false,true,128*1024,10000000,true)==-1);
    assert(pframeExperiment(3,false,false,false,false,128*1024-1,10000000,true)==-1);
    assert(pframeExperiment(3,false,false,false,false,128*1024,12000000,true)==-1);
    assert(pframeExperiment(3,false,false,false,false,128*1024,10000000,false)==-1);
    for(int mode=0;mode<6;mode++){
        Engine rx(60),tx(60);rx.receiver=true;rx.token=tx.token=123;
        auto* a=reinterpret_cast<sockaddr_in*>(&rx.peer);
        a->sin_family=AF_INET;a->sin_addr.s_addr=htonl(INADDR_LOOPBACK);rx.peerLen=sizeof(*a);
        assert(rx.init());sockaddr_in local{};socklen_t n=sizeof(local);
        assert(getsockname(rx.fd,reinterpret_cast<sockaddr*>(&local),&n)==0);
        tx.peer=rx.peer;reinterpret_cast<sockaddr_in*>(&tx.peer)->sin_port=local.sin_port;tx.peerLen=rx.peerLen;
        assert(tx.init());
        std::vector<uint8_t> large(200000,42),key(4096,17);
        std::vector<Frame> frames;
        std::thread reader([&]{auto stop=Clock::now()+2s;while(Clock::now()<stop&&frames.size()<3)if(auto f=rx.receiveUdp())frames.push_back(std::move(*f));});
        diagPframeMode.store(mode);
        assert(tx.sendFrame(1,KEY,1000000,0,key.data(),key.size(),10000000,3,false));
        assert(tx.sendFrame(2,0,1016667,0,large.data(),large.size(),10000000,3,false,90000));
        assert(diagPframeTrace[0]==mode&&diagPframeTrace[1]==int64_t(large.size()));
        assert(diagPframeTrace[17]==2&&diagPframeTrace[19]==1&&diagPframeTrace[14]*8==diagPframeTrace[2]);
        assert(diagPframeTrace[15]==(mode==5?2:3));
        assert(diagPframeTrace[16]==(mode==1?2:mode==2?8:4));
        assert(tx.sendFrame(3,0,1033334,0,large.data(),large.size(),10000000,3,true,90000));
        assert(diagPframeTrace[19]==0&&diagPframeTrace[15]==3&&diagPframeTrace[16]==4&&diagPframeTrace[17]==2);
        reader.join();assert(frames.size()==3&&frames[1].data==large&&frames[2].data==large&&rx.losses==0);
    }
    diagPframeMode.store(-1);
}
#endif
static void adaptiveLargeDeltaPreflight(){
    // beta.306: 786038 bytes, 3 parity shards, 89328 us remaining budget.
    // The existing gentle 80 Mbps ceiling cannot carry even the ideal wire
    // payload. No partial AU should reach the socket before recovery.
    Engine rx(60),tx(60);rx.receiver=true;rx.token=tx.token=123;
    auto* a=reinterpret_cast<sockaddr_in*>(&rx.peer);
    a->sin_family=AF_INET;a->sin_addr.s_addr=htonl(INADDR_LOOPBACK);rx.peerLen=sizeof(*a);
    assert(rx.init());sockaddr_in local{};socklen_t n=sizeof(local);
    assert(getsockname(rx.fd,reinterpret_cast<sockaddr*>(&local),&n)==0);
    tx.peer=rx.peer;reinterpret_cast<sockaddr_in*>(&tx.peer)->sin_port=local.sin_port;tx.peerLen=rx.peerLen;
    assert(tx.init());
    std::vector<uint8_t> impossible(786038,42),key(4096,17),viable(200000,31);
    assert(!tx.sendFrame(1,0,1000000,0,impossible.data(),impossible.size(),10000000,3,true,89328));
    assert(tx.txDatagrams==0&&tx.txCalls==0&&tx.txLargeDeltaMaxMbps==80);
    // Keep the original discontinuity/IDR path and viable adaptive P delivery.
    std::vector<Frame> frames;
    std::thread reader([&]{auto stop=Clock::now()+2s;while(Clock::now()<stop&&frames.size()<2)if(auto f=rx.receiveUdp())frames.push_back(std::move(*f));});
    assert(tx.sendFrame(2,KEY|DISCONTINUITY,1016667,0,key.data(),key.size(),10000000,3,true,90000));
    assert(tx.sendFrame(3,0,1033334,0,viable.data(),viable.size(),10000000,3,true,90000));
    reader.join();
    assert(frames.size()==2&&frames[0].id==2&&frames[0].data==key&&frames[1].id==3&&frames[1].data==viable&&rx.losses==0);
}
static void tcpFailureDiagnostics(){
    Engine tx;tx.tcp=true;
    const uint8_t bytes[]={1,2,3,4};
    assert(!tx.sendFrame(1,KEY,0,0,bytes,sizeof(bytes),12000000,3,false,1));
    assert(tx.tcpFailureStage==Engine::TCP_DEADLINE&&tx.tcpFailureErrno==ETIMEDOUT);
    int pair[2];assert(socketpair(AF_UNIX,SOCK_STREAM,0,pair)==0);
    tx.fd=pair[0];close(pair[1]);
    assert(!tx.sendFrame(2,KEY,0,0,bytes,sizeof(bytes),12000000));
    assert(tx.tcpFailureStage==Engine::TCP_HEADER&&tx.tcpFailureErrno==EPIPE);
    assert(tx.fd==-1);
    assert(!tx.writeAll(bytes,sizeof(bytes),Clock::now()-1ms));
    assert(tx.tcpFailureErrno==ETIMEDOUT);
    assert(socketpair(AF_UNIX,SOCK_STREAM,0,pair)==0);
    tx.fd=pair[0];
    assert(tx.sendFrame(3,KEY,0,0,bytes,sizeof(bytes),12000000));
    assert(tx.tcpFailureStage==Engine::TCP_NONE&&tx.tcpFailureErrno==0);
    assert(tx.tcpBytesRemaining==-1&&tx.tcpWouldBlock==0&&tx.tcpOutq==-1);
    close(pair[1]);
}
static void tcpPartialAssemblyDeadline(){
    // Exercise both split header and split body using real stream sockets.
    // Backdate the existing first-byte timestamp instead of sleeping.
    for(size_t prefix:{size_t(12),size_t(38)})for(bool expired:{false,true})for(bool tailReady:{false,true}){
        Engine rx;rx.tcp=true;rx.receiver=true;rx.token=123;
        int pair[2];assert(socketpair(AF_UNIX,SOCK_STREAM,0,pair)==0);
        rx.client=pair[0];
        uint8_t bytes[40]{};
        p32(bytes,TCP_MAGIC);p32(bytes+4,rx.token);p32(bytes+8,1);
        p32(bytes+12,KEY);p64(bytes+16,1000);p32(bytes+24,0);p32(bytes+28,4);
        bytes[36]=1;bytes[37]=2;bytes[38]=3;bytes[39]=4;
        p32(bytes+32,crc32(bytes+36,4));
        assert(send(pair[1],bytes,prefix,MSG_NOSIGNAL)==ssize_t(prefix));
        assert(!rx.receiveTcp());
        assert(rx.partial!=Clock::time_point{}&&rx.losses==0);
        assert(rx.headRead==std::min(prefix,size_t(36))&&rx.bodyRead==(prefix>36?prefix-36:0));
        if(expired)rx.partial=Clock::now()-200ms;
        if(tailReady)assert(send(pair[1],bytes+prefix,sizeof(bytes)-prefix,MSG_NOSIGNAL)==ssize_t(sizeof(bytes)-prefix));
        auto frame=rx.receiveTcp();
        if(expired){
            assert(!frame&&rx.client==-1&&rx.losses==1&&rx.packets==0);
            assert(rx.headRead==0&&rx.bodyRead==0&&rx.partial==Clock::time_point{});
            // A new connection can submit a fresh key without stale bytes.
            close(pair[1]);assert(socketpair(AF_UNIX,SOCK_STREAM,0,pair)==0);
            rx.client=pair[0];p32(bytes+8,2);
            assert(send(pair[1],bytes,sizeof(bytes),MSG_NOSIGNAL)==ssize_t(sizeof(bytes)));
            auto fresh=rx.receiveTcp();
            assert(fresh&&fresh->id==2&&fresh->data==std::vector<uint8_t>({1,2,3,4}));
            assert(rx.losses==1&&rx.packets==1);
        }else if(tailReady){
            assert(frame&&frame->id==1&&frame->data==std::vector<uint8_t>({1,2,3,4}));
            assert(rx.client>=0&&rx.losses==0&&rx.packets==1);
        }else{
            assert(!frame&&rx.client>=0&&rx.losses==0&&rx.packets==0);
            assert(rx.partial!=Clock::time_point{});
        }
        close(pair[1]);
    }
}
static void tcpBackpressureSnapshot(){
    Engine rx,tx;rx.tcp=tx.tcp=true;rx.receiver=true;rx.token=tx.token=123;
    auto* a=reinterpret_cast<sockaddr_in*>(&rx.peer);
    a->sin_family=AF_INET;a->sin_addr.s_addr=htonl(INADDR_LOOPBACK);a->sin_port=0;rx.peerLen=sizeof(*a);
    assert(rx.init());sockaddr_in local{};socklen_t len=sizeof(local);
    assert(getsockname(rx.fd,reinterpret_cast<sockaddr*>(&local),&len)==0);
    tx.peer=rx.peer;reinterpret_cast<sockaddr_in*>(&tx.peer)->sin_port=local.sin_port;tx.peerLen=rx.peerLen;
    assert(tx.init()&&tx.connectTcp());
    // Deliberately do not consume the receiver's TCP stream. Limit the
    // test sender buffer so a large frame cannot fit in the kernel queue.
    int small=8192;assert(setsockopt(tx.fd,SOL_SOCKET,SO_SNDBUF,&small,sizeof(small))==0);
    std::vector<uint8_t> bytes(MAX_FRAME,42);
    assert(!tx.sendFrame(1,0,0,0,bytes.data(),bytes.size(),12000000,3,false,60000));
    assert(tx.tcpFailureStage==Engine::TCP_BODY&&tx.tcpFailureErrno==ETIMEDOUT&&tx.fd==-1);
    assert(tx.tcpBytesRemaining>0&&tx.tcpBytesRemaining<=int64_t(bytes.size()));
    assert(tx.tcpWouldBlock>0&&tx.tcpOutq>=0&&tx.tcpUnacked>=0&&tx.tcpRtoUs>0);
    // Unsupported SIOCOUTQNSD may return -1; a supported count cannot be negative.
    assert(tx.tcpNotSent>=-1);
}
static void boundedLargeDeltaWakeCompensation(){
    const auto origin=Clock::now();
    for(int rate:{30000000,50000000,80000000,100000000})
        for(int bytes:{40,1320,2640,5280})
            for(int late=0;late<=2000;late+=10)for(bool compensate:{false,true}){
                Engine tx;tx.nextPacketBurst=origin;tx.burstStarted=origin+std::chrono::microseconds(late);
                tx.burstBytes=bytes;tx.burstPackets=4;tx.burstRate=rate;
                const auto start=tx.burstStarted;
                const auto duration=std::chrono::duration_cast<Clock::duration>(std::chrono::nanoseconds(int64_t(bytes)*8000000000LL/rate));
                tx.finishBurst(compensate);
                assert(tx.nextPacketBurst>=origin+duration);
                assert(tx.nextPacketBurst>=start);
                assert(tx.nextPacketBurst<=start+duration);
                if(!compensate)assert(tx.nextPacketBurst==start+duration);
                assert(tx.burstBytes==0&&tx.burstPackets==0&&tx.burstRate==0&&tx.burstStarted==Clock::time_point{});
                const auto debt=tx.nextPacketBurst;tx.finishBurst(compensate);assert(tx.nextPacketBurst==debt);
            }
    auto simulate=[&](bool compensate){
        Engine tx;tx.nextPacketBurst=origin;
        for(int i=0;i<100;i++){
            tx.burstStarted=tx.nextPacketBurst+80us;
            tx.burstBytes=5280;tx.burstPackets=4;tx.burstRate=100000000;
            tx.finishBurst(compensate);
        }
        return std::chrono::duration_cast<std::chrono::microseconds>(tx.nextPacketBurst-origin).count();
    };
    assert(simulate(false)==50240&&simulate(true)==42240);
}
static void ordinaryDeltaWindowWakeGuards(){
    assert(normalWindowWake(false,false,80000,10000000,0,0,45000,16667));
    assert(!normalWindowWake(true,false,80000,10000000,0,0,45000,16667));
    assert(!normalWindowWake(false,true,80000,10000000,0,0,45000,16667));
    assert(!normalWindowWake(false,false,LARGE_DELTA_BYTES,10000000,0,0,45000,16667));
    assert(!normalWindowWake(false,false,80000,16000001,0,0,45000,16667));
    assert(!normalWindowWake(false,false,80000,10000000,40,0,45000,16667));
    assert(!normalWindowWake(false,false,80000,10000000,0,80,45000,16667));
    assert(!normalWindowWake(false,false,80000,10000000,0,0,0,16667));
    assert(!normalWindowWake(false,false,80000,10000000,0,0,45000,33333));
    const auto origin=Clock::now()-2ms;
    auto schedule=[&](Clock::time_point until){
        Engine tx;tx.nextPacketBurst=origin;tx.burstStarted=origin+80us;
        tx.burstBytes=5280;tx.burstPackets=4;tx.burstRate=100000000;
        tx.finishBurst(true,until);
        return tx.nextPacketBurst-origin;
    };
    assert(schedule(origin)==schedule(Clock::time_point::max())+80us);
}
int main(){
    {Engine a(30),b(60);assert(&a.fpsTuning!=&b.fpsTuning);
     assert(!a.fpsTuning.preflightGentleLarge&&b.fpsTuning.preflightGentleLarge);
     for(auto* e:{&a,&b}){
         assert(e->fpsTuning.keyTargetMs==18&&e->fpsTuning.deltaTargetMs==8);
         assert(e->fpsTuning.slowEnterUs==27000&&e->fpsTuning.slowExitUs==23000);
         assert(e->fpsTuning.gentleKeyMs==16&&e->fpsTuning.gentleDeltaMs==10);
         assert(e->fpsTuning.keySpanMinUs==25000&&e->fpsTuning.keySpanMaxUs==50000);
         assert(e->recoveryWait(false,true,Clock::now())==50ms);
         assert(e->recoveryWait(false,false,Clock::now())==65ms);
         assert(e->recoveryWait(true,false,Clock::now())==120ms);
     }}
    boundedLargeDeltaWakeCompensation();
    ordinaryDeltaWindowWakeGuards();
    // beta.268: reject only when the ideal pacing time cannot fit.
    assert(largeDeltaFits(4000000,120000000,37856,0));
    assert(!largeDeltaFits(4000000,80000000,37856,0));
    assert(!largeDeltaFits(4000000,120000000,37856,10000));
    assert(!largeDeltaFits(1500000,120000000,1000,1000));
    {Engine e;e.setDeltaPacing(40,80);assert(e.normalDeltaMbps==40&&e.largeDeltaMbps==80);
     e.setDeltaPacing(0,121);assert(e.normalDeltaMbps==0&&e.largeDeltaMbps==0);
     e.tcp=true;e.setDeltaPacing(40,80);assert(e.normalDeltaMbps==0&&e.largeDeltaMbps==0);
     e.tcp=false;e.receiver=true;e.setDeltaPacing(40,80);assert(e.normalDeltaMbps==0&&e.largeDeltaMbps==0);
     e.receiver=false;e.smooth=true;e.setDeltaPacing(40,80);assert(e.normalDeltaMbps==0&&e.largeDeltaMbps==0);}
    tcpFailureDiagnostics();tcpBackpressureSnapshot();tcpPartialAssemblyDeadline();
    missingDeadlineUsesOldestSuccessor();gapAgeAcrossIdWrap();
    largeDeltaBudgetRoundTrip();
#ifdef UDPRDP_DIAGNOSTIC
    pframeDiagnosticRoundTrip();
#endif
    adaptiveLargeDeltaPreflight();
    explicitSourceRoundTrip(false);explicitSourceRoundTrip(true);
    explicitDiscontinuityResumesWithoutWaitingForOldReferences();
    highCadenceBudgetReservesTimeForDecode();
    crcMatchesIeeeAndUnalignedInputs();
    threeParityRoundTrip();
    pendingMemoryBound();
    explicitSendDeadlineIncludesPacingDebt();cancellationStopsTransport();roundTrip(false,false,true);roundTrip(true,false,true);
    reusedAssemblyClearsParityAndPadding();fourSuccessorsBoundRecovery();
    compactSingleShardParity();fastVerifiedKeyRecovery();highCadenceBacklogDeadline();
    partialProgressDoesNotExtendForever();isolatedDeltaTail();adaptivePacingRoundTrip();
    // Independent fast-path normal/large delta targets.
    assert(deltaPacingTargetMbps(false,false,LARGE_DELTA_BYTES-1,10000000,0,0)==0);
    assert(deltaPacingTargetMbps(false,false,LARGE_DELTA_BYTES,10000000,0,0)==50);
    assert(deltaPacingTargetMbps(false,false,LARGE_DELTA_BYTES,14000000,0,0)==60);
    assert(deltaPacingTargetMbps(false,false,LARGE_DELTA_BYTES,25000000,0,0)==0);
    assert(deltaPacingTargetMbps(false,false,LARGE_DELTA_BYTES-1,10000000,35,55)==35);
    assert(deltaPacingTargetMbps(false,false,LARGE_DELTA_BYTES,10000000,35,55)==55);
    assert(deltaPacingTargetMbps(true,false,LARGE_DELTA_BYTES,10000000,35,55)==0);
    assert(deltaPacingTargetMbps(false,true,LARGE_DELTA_BYTES,10000000,35,55)==0);
    assert(boundedPacingRate(40000000,200000,10000000,false,false,35)==35000000);
    assert(boundedPacingRate(120000000,1500000,10000000,false,false,50)==50000000);
    assert(boundedPacingRate(120000000,1500000,10000000,false,false,12)==46875000);
    assert(boundedPacingRate(120000000,1500000,10000000,false,false,120)==80000000);
    assert(boundedPacingRate(40000000,200000,10000000,false,true,55)==boundedPacingRate(40000000,200000,10000000,false,true));
    assert(boundedPacingRate(40000000,200000,10000000,true,false,55)==boundedPacingRate(40000000,200000,10000000,true,false));
    assert(boundedPacingRate(40000000,200000,4000000,false,true)==12000000);
    assert(boundedPacingRate(160000000,3200000,4000000,true,true)<=36000000);
    // Large AUTO delta bursts: drain earlier within the existing hard limit.
    // P1: beta.258 failed with 294316 payload bytes and 36462us remaining.
    const int64_t largeBits=3200000; // representative payload + RTP/RS overhead
    const auto urgent=autoLargeDeltaDeadlineUs(false,false,294316,10000000,0,36462,16667);
    assert(urgent==16667);
    assert(boundedPacingRate(120000000,largeBits,10000000,false,false,50,24000)==80000000);
    assert(boundedPacingRate(120000000,largeBits,10000000,false,false,50,24000,urgent)==120000000);
    const auto early=autoLargeDeltaDeadlineUs(false,false,294316,10000000,0,90000,16667);
    assert(early==16667);
    const auto earlyRate=boundedPacingRate(120000000,largeBits,10000000,false,false,50,24000,early);
    assert(earlyRate==120000000);
    assert(boundedPacingRate(120000000,1500000,10000000,false,false,50,24000,early)==62500000);
    // P1.1: allow the existing rate floor before a burst consumes the FIFO budget.
    assert(boundedPacingRate(120000000,2400000,10000000,false,false,50,24000,33334)==80000000);
    assert(boundedPacingRate(120000000,2400000,10000000,false,false,50,24000,early)==100000000);
    assert(autoLargeDeltaDeadlineUs(false,false,248180,10000000,0,23047,16667)==16667);
    // beta.260: reduce early queue buildup; an already-late AU still cannot exceed the existing ceiling.
    assert(autoLargeDeltaDeadlineUs(false,false,261230,10000000,0,19569,16667)==14569);
    assert(boundedPacingRate(120000000,1500000,10000000,false,false,50,
        pacingFloorUs(false,false,LARGE_DELTA_BYTES,10000000,0,90000,16667),early)==89998200);
    for(bool key:{false,true})for(bool gentle:{false,true})
        for(size_t bytes:{LARGE_DELTA_BYTES-1,LARGE_DELTA_BYTES})
            for(int bitrate:{0,10000000,16000000,16000001})
                for(int manual:{0,55})for(int budget:{0,5000,36462})
                    for(int cadence:{13999,14000,16667,20000,20001,33333}){
                        const auto d=autoLargeDeltaDeadlineUs(key,gentle,bytes,bitrate,manual,budget,cadence);
                        const bool eligible=!key&&!gentle&&bytes>=LARGE_DELTA_BYTES&&bitrate>0&&bitrate<=16000000&&manual==0&&budget>5000&&cadence>=14000&&cadence<=20000;
                        assert(d==(eligible?std::min(std::max(16000,cadence),budget-5000):0));
                    }
    assert(boundedPacingRate(120000000,largeBits,10000000,false,true,0,32000,urgent)==
           boundedPacingRate(120000000,largeBits,10000000,false,true,0,32000));
    assert(pacingFloorUs(false,false,LARGE_DELTA_BYTES,10000000,0,90000,16667)==16667);
    assert(pacingFloorUs(false,false,LARGE_DELTA_BYTES,10000000,0,27051,16667)==16667);
    assert(pacingFloorUs(false,false,LARGE_DELTA_BYTES,10000000,0,1000,16667)==16000);
    assert(pacingFloorUs(true,false,LARGE_DELTA_BYTES,10000000,0,27051,16667)==25000);
    assert(pacingFloorUs(false,true,LARGE_DELTA_BYTES,10000000,0,27051,16667)==32000);
    assert(pacingFloorUs(false,false,LARGE_DELTA_BYTES-1,10000000,0,27051,16667)==14667);
    assert(pacingFloorUs(false,false,LARGE_DELTA_BYTES,10000000,55,27051,16667)==32000);
    assert(pacingFloorUs(false,false,LARGE_DELTA_BYTES,25000000,0,27051,16667)==32000);
    assert(pacingFloorUs(false,false,LARGE_DELTA_BYTES,10000000,0,0,16667)==32000);
    assert(boundedPacingRate(120000000,1500000,10000000,false,false,50,24000)==62500000);
    assert(boundedPacingRate(120000000,3000000,10000000,false,false,50,16000)==80000000);
    for(int bitrate : {6000000,10000000,14000000,16000000})
        for(int budget : {1000,16000,27051,30142,30841,90000})
            for(int bits : {1400000,1600000,2500000,3500000}){
                const auto old=boundedPacingRate(120000000,bits,bitrate,false,false,50);
                const auto now=boundedPacingRate(120000000,bits,bitrate,false,false,50,
                    pacingFloorUs(false,false,LARGE_DELTA_BYTES,bitrate,0,budget,16667));
                assert(now>=old&&now<=80000000);
            }
    // Normal AUTO delta pacing at fast 60 Hz: only raise the existing
    // rate floor when wire size needs it; all other paths retain their policy.
    assert(pacingFloorUs(false,false,60*1024,10000000,0,45000,16667)==14667);
    assert(pacingFloorUs(false,false,60*1024,10000000,0,45000,33333)==32000);
    assert(pacingFloorUs(false,false,60*1024,10000000,0,45000,21000)==32000);
    assert(pacingFloorUs(false,false,60*1024,10000000,0,45000,10000)==32000);
    assert(pacingFloorUs(false,false,60*1024,10000000,35,45000,16667)==32000);
    assert(pacingFloorUs(false,true,60*1024,10000000,0,45000,16667)==32000);
    assert(pacingFloorUs(true,false,60*1024,10000000,0,45000,16667)==90000);
    assert(pacingFloorUs(false,false,60*1024,25000000,0,45000,16667)==32000);
    assert(pacingFloorUs(false,false,60*1024,10000000,0,0,16667)==32000);
    assert(boundedPacingRate(40000000,200000,10000000,false,false,0,14667)==30000000);
    assert(boundedPacingRate(80000000,600000,10000000,false,false,0,14667)==40908161);
    for(int bitrate : {6000000,10000000,14000000,16000000})
        for(int cadence : {14000,16667,18000,20000})
            for(int bits : {100000,300000,600000,900000,1400000}){
                const auto old=boundedPacingRate(120000000,bits,bitrate,false,false);
                const auto now=boundedPacingRate(120000000,bits,bitrate,false,false,0,
                    pacingFloorUs(false,false,60*1024,bitrate,0,45000,cadence));
                assert(now>=old&&now<=80000000);
                if(bits<=old*14/1000)assert(now==old);
            }
    for(int bitrate : {6000000,10000000,14000000,16000000})
        for(int budget : {1000,16000,27051,30142,30841,90000})
            for(int cadence : {10000,16667,33333})
                assert(pacingFloorUs(false,false,LARGE_DELTA_BYTES,bitrate,0,budget,cadence)==
                    (cadence==16667&&budget>5000?std::min(16667,budget-5000):std::clamp(budget-5000,16000,24000)));
    // TEST20 beta.263: 341840 B, 3 parity shards, 31386us remaining.
    const auto testDeadline=autoLargeDeltaDeadlineUs(false,false,341840,10000000,0,31386,16667);
    const int64_t testBits=(341840LL+(268+27*3)*40+27*1280*3)*8;
    const auto testRate=boundedPacingRate(120000000,testBits,10000000,false,false,50,
        pacingFloorUs(false,false,341840,10000000,0,31386,16667),testDeadline);
    assert(testRate==120000000 && testBits*1000000/testRate<31386);
    assert(testBits*1000000/100000000>31386);
    assert(pacingFloorUs(false,false,139039,10000000,0,13963,16667)==8963);
    assert(boundedPacingRate(120000000,1400000,10000000,false,false,50,8963,8963)==120000000);
    // Clean large IDR: use the existing bounded rate floor, not a new queue.
    assert(pacingFloorUs(true,false,64*1024,10000000,0,120000,16667)==33334);
    assert(pacingFloorUs(true,true,64*1024,10000000,0,120000,16667)==90000);
    assert(pacingFloorUs(true,false,64*1024,10000000,0,120000,33333)==90000);
    assert(pacingFloorUs(true,false,64*1024,25000000,0,120000,16667)==90000);
    assert(pacingFloorUs(true,false,64*1024,10000000,0,0,16667)==90000);
    assert(pacingFloorUs(true,false,64*1024-1,10000000,0,120000,16667)==90000);
    for(int bitrate : {6000000,10000000,14000000,16000000})
        for(int cadence : {14000,16667,18000,20000})
            for(int bits : {600000,1500000,2500000,4000000}){
                const auto old=boundedPacingRate(40000000,bits,bitrate,true,false);
                const auto now=boundedPacingRate(40000000,bits,bitrate,true,false,0,
                    pacingFloorUs(true,false,128*1024,bitrate,0,120000,cadence));
                assert(now>=old&&now<=100000000);
                assert(boundedPacingRate(40000000,bits,bitrate,true,true,0,
                    pacingFloorUs(true,true,128*1024,bitrate,0,120000,cadence))==
                    boundedPacingRate(40000000,bits,bitrate,true,true));
            }
    // Preserve ordinary preset behavior, but a 50 Mbps source plus parity
    // must not be paced below its sustainable wire rate by a software cap.
    assert(boundedPacingRate(120000000,270000,12000000,false,true)==30000000);
    assert(boundedPacingRate(120000000,270000,12000000,false,false)==36000000);
    assert(boundedPacingRate(120000000,2400000,12000000,true,false)==48000000);
    assert(boundedPacingRate(120000000,2400000,12000000,true,true)==30000000);
    assert(boundedPacingRate(120000000,1120000,25000000,false,true)==60000000);
    assert(boundedPacingRate(120000000,1120000,50000000,false,true)==100000000);
    assert(boundedPacingRate(160000000,12000000,50000000,true,true)==133333333);
    assert(boundedPacingRate(1000000000,100000000,50000000,false,false)==120000000);
    assert(boundedPacingRate(1000000000,100000000,50000000,true,false)==160000000);
    adaptiveRecoveryDeadlineBounds();roundTrip(false,true);assert(smoothRate(400000,8000000,40000,false)<smoothRate(400000,8000000,16667,false));assert(smoothRate(10000000,12000000,16667,true)==140000000);confirmedBlackoutShortensOnlyMissingWait();batchedLargeFrame();pacingChargesElapsedWork();lateSkippedEvidence();burstDebtSurvivesFrameBoundary();lateWholeFrameWithinRecoveryWindow();batchPreservesEveryFrame();wideGapKeepsCompleteSuccessors();boundedPressureKeepsSuccessors();queuedDatagramGraceIsBounded();reorderAcrossIdWrap();futureIdrPreservesReferences();countEveryMissingId();rejectBadCrc();repairTwo();reorderedGap();boundedAssembly();roundTrip(false);roundTrip(true);std::cout<<"Native UDP and TCP loopback passed\n";}
