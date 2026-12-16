#ifndef _GNU_SOURCE
#define _GNU_SOURCE
#endif
#include "fec.hpp"
#include "local_ltr_series.hpp"
#ifdef UDPRDP_DIAGNOSTIC
#include "diagnostic_impairment.hpp"
#include <mutex>
#endif
#include <jni.h>
#include <sys/socket.h>
#include <sys/ioctl.h>
#include <linux/sockios.h>
#include <cstddef>
#include <netinet/in.h>
#include <netinet/tcp.h>
#include <poll.h>
#include <fcntl.h>
#include <unistd.h>
#include <cerrno>
#include <chrono>
#include <ctime>
#include <thread>
#include <vector>
#include <map>
#include <memory>
#include <algorithm>
#include <limits>
#include <atomic>
#include <string>

namespace {
using Clock=std::chrono::steady_clock;
using namespace std::chrono_literals;
#ifdef UDPRDP_DIAGNOSTIC
std::atomic<int> diagMode{0};
std::atomic<int> diagPframeMode{-1};
struct DiagLocalSeries {
    uint32_t token=0,before=0,after=0;
    int count=0;
    Clock::time_point deadline{};
};
std::mutex diagSeriesMutex;
DiagLocalSeries diagSeries;
bool hasExactLocalSeries(uint32_t token,uint32_t previous,uint32_t expected,uint32_t successor,Clock::time_point now){
    std::lock_guard<std::mutex> lock(diagSeriesMutex);
    return now<diagSeries.deadline&&diag_impairment::exactLocalSeries(diagSeries.token,diagSeries.before,
        diagSeries.after,diagSeries.count,token,previous,expected,successor);
}
// Thread-local last large AU trace, read immediately by the existing TX owner.
thread_local std::array<int64_t,21> diagPframeTrace{};
struct PframeTrace {
    bool enabled=false;
    Clock::time_point start{};
    PframeTrace(int mode,size_t n,Clock::time_point at):enabled(mode>=0),start(at){
        if(enabled){diagPframeTrace.fill(0);diagPframeTrace[0]=mode;diagPframeTrace[1]=int64_t(n);}
    }
    static int64_t us(Clock::time_point a,Clock::time_point b){
        return std::chrono::duration_cast<std::chrono::microseconds>(b-a).count();
    }
    void add(size_t i,int64_t v){if(enabled)diagPframeTrace[i]+=v;}
    void set(size_t i,int64_t v){if(enabled)diagPframeTrace[i]=v;}
    ~PframeTrace(){if(enabled)set(18,us(start,Clock::now()));}
};
int pframeExperiment(int mode,bool tcp,bool receiver,bool smooth,bool key,size_t bytes,int bitrate,bool fast){
    return !tcp&&!receiver&&!smooth&&!key&&bytes>=128*1024&&bitrate==10000000&&fast?mode:-1;
}
std::atomic<int64_t> diagDropped{0},diagReordered{0},diagStalled{0};
#endif
constexpr size_t HEADER=40, MAX_FRAME=4*1024*1024;
constexpr size_t MAX_PENDING_FRAMES=16, MAX_PENDING_BYTES=32*1024*1024;
constexpr size_t RX_BATCH=16, TX_BATCH=8;
constexpr size_t LARGE_DELTA_BYTES=128*1024;
int udpSendCapUs(bool key,size_t bytes){return key?120000:bytes>=LARGE_DELTA_BYTES?90000:45000;}
constexpr auto QUEUED_DATAGRAM_GRACE=8ms;
// Recovery-only deadlines: clean frames still leave immediately.
constexpr auto MISSING_FRAME_WAIT=50ms;
constexpr auto DELTA_FRAME_WAIT=65ms;
constexpr auto KEY_FRAME_WAIT=120ms;
constexpr uint32_t TCP_MAGIC=0x55525034;
constexpr int KEY=1, CONFIG=2, END=4, DISCONTINUITY=16;
uint16_t u16(const uint8_t* b){return uint16_t(uint16_t(b[0])<<8|b[1]);}
uint32_t u32(const uint8_t* b){return uint32_t(u16(b))<<16|u16(b+2);}
uint64_t u64(const uint8_t* b){return uint64_t(u32(b))<<32|u32(b+4);}
void p16(uint8_t* b,uint16_t v){b[0]=uint8_t(v>>8);b[1]=uint8_t(v);}
void p32(uint8_t* b,uint32_t v){p16(b,uint16_t(v>>16));p16(b+2,uint16_t(v));}
void p64(uint8_t* b,uint64_t v){p32(b,uint32_t(v>>32));p32(b+4,uint32_t(v));}
int32_t delta(uint32_t a,uint32_t b){return static_cast<int32_t>(a-b);}
int groupSize(int flags){return flags&KEY?6:10;}
// The last group may have only a short shard. Its parity has
// exactly the longest data-shard length in that group; implicit zero padding.
size_t parityBytes(size_t total,int groupStart){
    return std::min(rs::SHARD,total-size_t(groupStart)*rs::SHARD);
}
// Bound bursts by actual codec rate, with explicit room for a large recovery AU.
int64_t boundedPacingRate(int64_t desired,int64_t wireBits,int bitrate,bool key,bool gentle,int deltaTargetMbps=0,int floorUs=0,int autoLargeDeadlineUs=0){
    const int64_t base=std::max<int64_t>(1,bitrate);
    // The encoder target excludes RTP/FEC overhead. A fixed 60 Mbps delta
    // cap cannot carry a 50 Mbps stream with 30% parity even before headers.
    // Preserve the established limits at ordinary presets; expand only at
    // high selected bitrates, within the existing fast-path burst limits.
    const int64_t softLimit=key?std::max<int64_t>(80000000,base*5/2):
                                std::max<int64_t>(60000000,base*2);
    int64_t hardLimit=key?std::clamp<int64_t>(base*16/5,100000000,160000000):
                                std::clamp<int64_t>(base*12/5,80000000,120000000);
    // Use the existing fast delta ceiling only when a clean AUTO large AU
    // needs it to fit its remaining time.
    if(!key&&!gentle&&bitrate>0&&bitrate<=16000000&&autoLargeDeadlineUs>0)
        hardLimit=std::max(hardLimit,std::min<int64_t>(120000000,
            (wireBits*1000000+autoLargeDeadlineUs-1)/autoLargeDeadlineUs));
    const int64_t burstRate=base<=16000000 && !(key&&!gentle) ? base*(gentle?5:6)/2 : base*(gentle?3:4);
    int64_t cap=std::clamp<int64_t>(burstRate,12000000,std::min(softLimit,hardLimit));
    // Delta targets apply only to the fast path; keep all existing safety bounds.
    if(!key&&!gentle&&deltaTargetMbps>=12&&deltaTargetMbps<=120){
        cap=std::min<int64_t>(hardLimit,int64_t(deltaTargetMbps)*1000000);
        desired=cap;
    }
    // Keep margin for FEC computation and system calls before the hard deadline.
    const int64_t deadlineFloor=wireBits*1000000/(floorUs>0?floorUs:(key?90000:32000));
    return std::max<int64_t>(1,std::min(hardLimit,
        std::max(deadlineFloor,std::min(desired,cap))));
}
// Target one fast source slot (at least 16ms) before backlog forms.
// Keep the remaining-budget margin and the existing 120Mbps fast delta ceiling.
// Manual, slow-cadence and pressure paths retain their previous caps.
int autoLargeDeltaDeadlineUs(bool key,bool gentle,size_t bytes,int bitrate,int manualMbps,int budgetUs,int64_t cadenceUs){
    if(key||gentle||bytes<LARGE_DELTA_BYTES||bitrate<=0||bitrate>16000000||manualMbps!=0||budgetUs<=5000||cadenceUs<14000||cadenceUs>20000)return 0;
    return int(std::min<int64_t>(std::max<int64_t>(16000,cadenceUs),budgetUs-5000));
}
// Reserve time for subsequent pictures without increasing queue or send deadlines.
// Keep the original hard rate cap, manual targets and pressure/film paths.
int pacingFloorUs(bool key,bool gentle,size_t bytes,int bitrate,int manualMbps,int budgetUs,int64_t cadenceUs){
    // Large IDR on the clean fast path: reserve time for dependent pictures.
    // The existing hard rate cap and pressure fallback remain authoritative.
    if(key){
        if(gentle||bytes<64*1024||bitrate<=0||bitrate>16000000||budgetUs<=0||cadenceUs<14000||cadenceUs>20000)return 90000;
        return int(std::clamp<int64_t>(std::min<int64_t>(cadenceUs*2,budgetUs-5000),25000,35000));
    }
    if(gentle||bitrate<=0||bitrate>16000000||manualMbps!=0||budgetUs<=0)return 32000;
    if(bytes>=LARGE_DELTA_BYTES){
        const int target=autoLargeDeltaDeadlineUs(key,gentle,bytes,bitrate,manualMbps,budgetUs,cadenceUs);
        return target>0?target:std::clamp(budgetUs-5000,16000,24000);
    }
    // Only the established fast 60 Hz cadence: a normal AU must not consume
    // multiple frame slots merely because its AUTO rate is capped at 3x bitrate.
    // Small AUs retain their old rate; leave 2 ms for TX work/scheduling.
    if(cadenceUs<14000||cadenceUs>20000)return 32000;
    return int(std::clamp<int64_t>(cadenceUs-2000,14000,16000));
}
// Same threshold as the existing large-delta recovery budget.
int deltaPacingTargetMbps(bool key,bool gentle,size_t bytes,int bitrate,int normalMbps,int largeMbps){
    if(key||gentle)return 0;
    const bool large=bytes>=LARGE_DELTA_BYTES;
    const int requested=large?largeMbps:normalMbps;
    if(requested>=12&&requested<=120)return requested;
    return large&&bitrate>0&&bitrate<=16000000?std::clamp(bitrate/1000000*5,12,60):0;
}
// Reuse wake compensation for queued ordinary AUTO deltas only on clean
// fast cadence, inside an original LargeDeltaWindow. No rate change.
bool normalWindowWake(bool key,bool gentle,size_t bytes,int bitrate,int normalMbps,int largeMbps,int budgetUs,int64_t cadenceUs){
    return !key&&!gentle&&bytes<LARGE_DELTA_BYTES&&bitrate>0&&bitrate<=16000000&&
        normalMbps==0&&largeMbps==0&&budgetUs>0&&cadenceUs>=14000&&cadenceUs<=20000;
}
// Optimistic lower bound: the final batch needs no trailing pacing wait.
// Never start a clean large AU that cannot fit even at the selected rate.
bool largeDeltaFits(int64_t wireBits,int64_t rate,int64_t remainingUs,int64_t debtUs,int batch=4){
    const int64_t finalBatchBits=batch*int64_t(HEADER+rs::SHARD)*8;
    return remainingUs>debtUs && std::max<int64_t>(0,wireBits-finalBatchBits)*1000000 <= rate*(remainingUs-debtUs);
}
int64_t smoothRate(int64_t wireBits,int bitrate,int64_t cadenceUs,bool key){
    const int64_t budgetUs=key?std::clamp<int64_t>(cadenceUs*3/4,12000,30000):std::clamp<int64_t>(cadenceUs*3/5,7000,24000);
    // Include repair overhead and leave room for encoder peaks, but avoid the 180/240 Mbps bursts.
    return std::clamp<int64_t>(std::max(int64_t(bitrate)*5/2,wireBits*1000000/budgetUs),20000000,key?140000000:100000000);
}
uint32_t crc32(const uint8_t* b,size_t n){
    // IEEE CRC32, slicing-by-8. Same polynomial and wire value as the
    // bytewise implementation; no ARM CRC extension or aligned load required.
    static const auto table=[]{
        std::array<std::array<uint32_t,256>,8> t{};
        for(uint32_t i=0;i<256;i++){
            uint32_t x=i;
            for(int j=0;j<8;j++)x=(x>>1)^((x&1)?0xedb88320u:0);
            t[0][i]=x;
        }
        for(size_t row=1;row<t.size();row++)for(size_t i=0;i<256;i++){
            const uint32_t x=t[row-1][i];t[row][i]=t[0][x&255]^(x>>8);
        }
        return t;
    }();
    uint32_t c=0xffffffffu;
    while(n>=8){
        c^=uint32_t(b[0])|(uint32_t(b[1])<<8)|(uint32_t(b[2])<<16)|(uint32_t(b[3])<<24);
        c=table[7][c&255]^table[6][(c>>8)&255]^table[5][(c>>16)&255]^table[4][c>>24]
            ^table[3][b[4]]^table[2][b[5]]^table[1][b[6]]^table[0][b[7]];
        b+=8;n-=8;
    }
    while(n--){c=table[0][(c^*b++)&255]^(c>>8);}
    return c^0xffffffffu;
}
int nonblockSocket(int family,int type){
    int fd=socket(family,type,0);
    if(fd<0)return -1;
    if(fcntl(fd,F_SETFL,fcntl(fd,F_GETFL,0)|O_NONBLOCK)<0){close(fd);return -1;}
    fcntl(fd,F_SETFD,FD_CLOEXEC);
    int size=type==SOCK_STREAM?64*1024:1024*1024;
    setsockopt(fd,SOL_SOCKET,SO_RCVBUF,&size,sizeof(size));
    size=128*1024;setsockopt(fd,SOL_SOCKET,SO_SNDBUF,&size,sizeof(size));
    if(type==SOCK_STREAM){int one=1;setsockopt(fd,IPPROTO_TCP,TCP_NODELAY,&one,sizeof(one));}
    return fd;
}
bool pinInterface(int fd,const char* iface){
    return iface && *iface && setsockopt(fd,SOL_SOCKET,SO_BINDTODEVICE,iface,strlen(iface)+1)==0;
}
void closeFd(int& fd){if(fd>=0){close(fd);fd=-1;}}
bool sameHost(const sockaddr_storage& a,const sockaddr_storage& b){
    if(a.ss_family!=b.ss_family)return false;
    if(a.ss_family==AF_INET)return reinterpret_cast<const sockaddr_in*>(&a)->sin_addr.s_addr==reinterpret_cast<const sockaddr_in*>(&b)->sin_addr.s_addr;
    return memcmp(&reinterpret_cast<const sockaddr_in6*>(&a)->sin6_addr,&reinterpret_cast<const sockaddr_in6*>(&b)->sin6_addr,16)==0;
}
struct Frame {
    uint32_t id=0,flags=0;uint64_t pts=0;int32_t enc=-1;
    std::vector<uint8_t> data;
    Clock::time_point firstPacket{};
};
struct Group {
    unsigned mask=0,parity=0;
    rs::Shard p{},q{},r{};
};
struct Pending {
    uint32_t id,flags,total,crc;uint64_t pts;int32_t enc;
    int k,count,received=0;
    Clock::time_point first=Clock::now(),last=first,lastProgress=first;
    std::chrono::milliseconds tailAfter{0}; // original expiry, relative to first
    std::vector<rs::Shard> data;
    std::vector<Group> groups;
    Pending(uint32_t i,uint32_t f,uint32_t t,uint64_t ts,int32_t e,uint32_t checksum=0):
        id(i),flags(f),total(t),crc(checksum),pts(ts),enc(e),k(groupSize(f)),
        count(int((t+rs::SHARD-1)/rs::SHARD)),data(count),groups((count+k-1)/k){}
    void reset(uint32_t i,uint32_t f,uint32_t t,uint64_t ts,int32_t e,uint32_t checksum){
        id=i;flags=f;total=t;crc=checksum;pts=ts;enc=e;k=groupSize(f);
        count=int((t+rs::SHARD-1)/rs::SHARD);received=0;
        first=last=lastProgress=Clock::now();tailAfter=0ms;verifiedFrame.reset();
        data.resize(count);groups.resize((count+k-1)/k);
        // Only the short last shard needs zero padding. Absent shards are
        // never read by RS until reconstructed. Parity is reset on insertion.
        data.back().fill(0);
        for(auto& g:groups){g.mask=0;g.parity=0;}
    }
    size_t reservedBytes()const{return data.capacity()*sizeof(rs::Shard)+groups.capacity()*sizeof(Group);}
    bool complete()const{return received==count;}
    int add(int index,int parity,const uint8_t* b,size_t n){
        const int gi=index/k,start=gi*k,actual=std::min(k,count-start);
        auto& g=groups[gi];
        if(g.mask==((1u<<actual)-1))return 0;
        if(parity){
            unsigned bit=1u<<(parity-1);
            if(g.parity&bit)return 0;
            {auto& shard=parity==1?g.p:parity==2?g.q:g.r;memcpy(shard.data(),b,n);if(n<shard.size())std::fill(shard.begin()+n,shard.end(),0);g.parity|=bit;}
        }else{
            unsigned bit=1u<<(index-start);
            if(g.mask&bit)return 0;
            memcpy(data[index].data(),b,n);g.mask|=bit;received++;
        }
        int missing=actual-__builtin_popcount(g.mask);
        if(missing<1 || missing>3 || missing>__builtin_popcount(g.parity))return 0;
        int nfix=rs::repair(data.data()+start,actual,g.mask,g.parity&1?&g.p:nullptr,g.parity&2?&g.q:nullptr,g.parity&4?&g.r:nullptr);
        if(nfix){g.mask=(1u<<actual)-1;received+=nfix;}
        return nfix;
    }
    Frame finish(std::vector<uint8_t> reuse={}){
        static_assert(sizeof(rs::Shard)==rs::SHARD,"Shard storage must be contiguous");
        Frame f;f.id=id;f.flags=flags|END;f.pts=pts;f.enc=enc;f.data=std::move(reuse);f.data.resize(total);f.firstPacket=first;
        memcpy(f.data.data(),data.data(),total);
        return f;
    }
    std::unique_ptr<Frame> verifiedFrame; // only set after full CRC validation
};
// Separate negotiated-FPS tuning entries; shared cadence estimator and bounds.
struct NativeFpsTuning {
    int keyTargetMs,deltaTargetMs,slowEnterUs,slowExitUs;
    int gentleKeyMs,gentleDeltaMs,keySpanMinUs,keySpanMaxUs;
    int missingWaitMs,deltaWaitMs,keyWaitMs;
    bool preflightGentleLarge;
};
constexpr NativeFpsTuning NATIVE_30{18,8,27000,23000,16,10,25000,50000,50,65,120,false};
constexpr NativeFpsTuning NATIVE_60{18,8,27000,23000,16,10,25000,50000,50,65,120,true};
constexpr const NativeFpsTuning& nativeFpsTuning(int fps){return fps==30?NATIVE_30:NATIVE_60;}
struct Engine {
    explicit Engine(int fps=60):fpsTuning(nativeFpsTuning(fps)),fps60(fps==60){}
    const NativeFpsTuning& fpsTuning;
    const bool fps60;
#ifdef UDPRDP_DIAGNOSTIC
    uint64_t diagBatch=0;
    int impairmentMode() const {
        return receiver && !tcp && peer.ss_family==AF_INET && reinterpret_cast<const sockaddr_in*>(&peer)->sin_addr.s_addr==htonl(INADDR_LOOPBACK) ? diagMode.load(std::memory_order_relaxed):0;
    }
#endif
    std::atomic<bool> cancelled{false};
    sockaddr_storage peer{};socklen_t peerLen=0;
    sockaddr_storage localRoute{};bool hasRoute=false;std::string routeInterface;
    bool configureRoute(int socket,bool bindSource){
        if(!routeInterface.empty() && !pinInterface(socket,routeInterface.c_str()))return false;
        if(!hasRoute || !bindSource)return true;
        auto source=localRoute;reinterpret_cast<sockaddr_in*>(&source)->sin_port=0;
        return bind(socket,reinterpret_cast<sockaddr*>(&source),sizeof(sockaddr_in))==0;
    }
    uint32_t token=0;bool tcp=false,receiver=false,videoQos=false,smooth=false,ltrExtended=false;
    int normalDeltaMbps=0,largeDeltaMbps=0;
    void setDeltaPacing(int normal,int large){
        if(tcp||receiver||smooth)return;
        normalDeltaMbps=normal>=12&&normal<=120?normal:0;
        largeDeltaMbps=large>=12&&large<=120?large:0;
    }
    uint64_t previousTxPts=0;int64_t cadenceUs=16667;bool slowCadence=false;
    int fd=-1,client=-1;uint16_t seq=0;
    int64_t losses=0,repaired=0,packets=0,invalid=0;
    int64_t tailWaitMs=0;
    int64_t partialExpired=0,missingSkipped=0,windowSkipped=0,crcFailed=0;
    int64_t socketDrops=0,fullRxBatches=0;
    int receiveBuffer=-1;
    bool overflowSupported=false,timestampSupported=false;
    // Interval counters; timestamps and sequence high-water mark persist across snapshots.
    int64_t rawGapUs=-1,kernelGapUs=-1,kernelLagUs=-1,seqHoles=0,seqBack=0;
    int64_t lateSkippedPackets=0,lateSkippedFrames=0,pendingMax=0,assemblyMaxUs=-1,missingShards=0,maxSkip=0,rxBytes=0;
    int64_t firstSkip=-1,lastSkip=-1,firstDelivered=-1,lastDelivered=-1;
    int64_t fastRecovery=0,dependencyDiscard=0;
    uint64_t lastDeliveredPts=0;
    uint32_t lastDeliveredId=0;
    int64_t rxCadenceUs=0;
    int cadenceSamples=0;
    std::vector<uint8_t> txScratch; // network-thread-owned reusable JNI copy
    std::unique_ptr<Frame> stagedRx; // held only between synchronous worker JNI calls
    Clock::time_point lastPacketAt{},lastBlackout{};
    int64_t lastKernelUs=0;
    bool haveSeq=false;uint16_t highSeq=0;
    struct Skipped {uint32_t id=0;bool valid=false,seen=false;};
    std::array<Skipped,64> skippedIds{};
    size_t skipCursor=0;
    void rememberSkip(uint32_t first,int count){
        if(count<=0)return;
        if(firstSkip<0)firstSkip=first;
        lastSkip=uint32_t(first+uint32_t(count)-1);
        maxSkip=std::max<int64_t>(maxSkip,count);
        const int keep=std::min(count,int(skippedIds.size()));
        for(int i=count-keep;i<count;i++){
            skippedIds[skipCursor]={first+uint32_t(i),true,false};
            skipCursor=(skipCursor+1)%skippedIds.size();
        }
    }
    void observePacket(uint16_t sequence,size_t bytes,int64_t kernelUs){
        auto now=Clock::now();
        const bool kernelBlackout=kernelUs>0&&lastKernelUs>0&&kernelUs-lastKernelUs>=100000&&kernelUs-lastKernelUs<5000000;
        if(lastPacketAt!=Clock::time_point{})
            rawGapUs=std::max<int64_t>(rawGapUs,std::chrono::duration_cast<std::chrono::microseconds>(now-lastPacketAt).count());
        lastPacketAt=now;rxBytes+=bytes;
        if(kernelUs>0){
            if(lastKernelUs>0&&kernelUs>=lastKernelUs&&kernelUs-lastKernelUs<5000000)
                kernelGapUs=std::max(kernelGapUs,kernelUs-lastKernelUs);
            lastKernelUs=kernelUs;
            auto wall=std::chrono::duration_cast<std::chrono::microseconds>(std::chrono::system_clock::now().time_since_epoch()).count();
            if(wall>=kernelUs&&wall-kernelUs<5000000)kernelLagUs=std::max<int64_t>(kernelLagUs,wall-kernelUs);
        }
        if(!haveSeq){haveSeq=true;highSeq=sequence;}
        else{
            uint16_t advance=uint16_t(sequence-highSeq);
            if(advance>0&&advance<0x8000u){if(advance>1&&kernelBlackout)lastBlackout=now;seqHoles+=advance-1;highSeq=sequence;}
            else seqBack++;
        }
    }
    uint32_t lastOverflow=0;
    std::map<uint32_t,std::unique_ptr<Pending>> pending;
    std::vector<std::unique_ptr<Pending>> freePending;
    std::vector<uint8_t> rxScratch;
    static constexpr size_t CACHE_BYTES=8*1024*1024;
    size_t cachedPendingBytes=0;
    bool memoryPressure=false;
    std::unique_ptr<Pending> acquirePending(uint32_t id,uint32_t flags,uint32_t total,uint64_t pts,int32_t enc,uint32_t crc){
        if(freePending.empty())return std::make_unique<Pending>(id,flags,total,pts,enc,crc);
        auto p=std::move(freePending.back());freePending.pop_back();cachedPendingBytes-=p->reservedBytes();
        p->reset(id,flags,total,pts,enc,crc);return p;
    }
    auto retirePending(std::map<uint32_t,std::unique_ptr<Pending>>::iterator it){
        auto p=std::move(it->second);auto next=pending.erase(it);p->verifiedFrame.reset();
        const auto bytes=p->reservedBytes();
        if(freePending.size()<4 && bytes<=CACHE_BYTES-cachedPendingBytes){cachedPendingBytes+=bytes;freePending.push_back(std::move(p));}
        return next;
    }
    void recycleFrame(std::unique_ptr<Frame> f){if(f&&f->data.capacity()<=MAX_FRAME&&f->data.capacity()>rxScratch.capacity())rxScratch=std::move(f->data);}
    bool haveExpected=false;uint32_t expected=0;
    Clock::time_point gap{};
    int assemblySamples=0;
    int64_t assemblyEwmaUs=0;
    Clock::time_point recentLate{};
    std::chrono::milliseconds deltaRecoveryCap()const {
        if(cadenceSamples<12||rxCadenceUs<5000||rxCadenceUs>22000)return 105ms;
        // Mirror the shared delta age budget, reserve 15ms for decode. Use
        // measured cadence only after enough samples; never shorten key waits.
        const auto whole=std::clamp<int64_t>(rxCadenceUs*7/1000,100,180);
        return std::chrono::milliseconds(std::clamp<int64_t>(whole-15,85,105));
    }
    // At 60 fps the shared 7-frame age limit leaves 101 ms before the decode reserve.
    auto tailLimit()const {return std::min(deltaRecoveryCap(),101ms);}
    bool canWaitForTail(const Pending& f)const {
        return receiver&&!tcp&&!smooth&&ltrExtended&&fps60&&cadenceSamples>=12&&
            rxCadenceUs>=14000&&rxCadenceUs<=20000&&!memoryPressure&&
            lastDeliveredPts&&expected==lastDeliveredId+1u&&f.flags==0&&f.total<LARGE_DELTA_BYTES&&
            f.count-f.received>=1&&f.count-f.received<=2;
    }
    void chargeTailWait(const Pending& f,Clock::time_point now){
        if(f.tailAfter>0ms)
            tailWaitMs=std::chrono::duration_cast<std::chrono::milliseconds>(now-f.first-f.tailAfter).count();
    }
    std::chrono::milliseconds recoveryWait(bool key,bool missing,Clock::time_point now)const {
        const auto baseline=std::chrono::milliseconds(missing?fpsTuning.missingWaitMs:(key?fpsTuning.keyWaitMs:fpsTuning.deltaWaitMs));
        if(assemblySamples<12)return baseline;
        const bool late=recentLate!=Clock::time_point{}&&now-recentLate<5s;
        // Only incomplete frames wait. A clean frame is delivered immediately.
        const int64_t measured=assemblyEwmaUs/1000;
        const int64_t extra=late?20:0;
        if(missing)return std::chrono::milliseconds(std::clamp<int64_t>(35+measured*2+extra,35,85));
        if(key)return std::chrono::milliseconds(std::clamp<int64_t>(80+measured*3+extra,80,140));
        return std::min(deltaRecoveryCap(),std::chrono::milliseconds(std::clamp<int64_t>(45+measured*2+extra,45,105)));
    }
    // Large access units are more exposed to Wi-Fi burst delay. A partial frame
    // with genuine recent progress gets a short extension, never a new deadline.
    std::chrono::milliseconds partialWait(const Pending& f,Clock::time_point now)const {
        const bool key=(f.flags&KEY)!=0;
        auto wait=recoveryWait(key,false,now);
        const bool largeDelta=!key&&f.total>=LARGE_DELTA_BYTES;
        if(assemblySamples<12&&!largeDelta)return wait;
        if(key && f.count>=128)wait=std::max(wait,120ms);
        if(!key && (f.count>=128||largeDelta))wait=std::max(wait,70ms);
        const auto cap=key?140ms:deltaRecoveryCap();
        if(now-f.lastProgress<=8ms && f.lastProgress>f.first)
            wait=std::min(cap,std::max(wait+12ms,largeDelta?95ms:0ms));
        return std::min(cap,wait);
    }
    // Sender-only state: never restart the burst budget at frame boundaries.
    Clock::time_point nextPacketBurst{},burstStarted{};
    size_t burstBytes=0;
    int burstPackets=0;
    int64_t burstRate=0;
    int64_t txDatagrams=0,txCalls=0,txPartial=0,txBlocked=0,txMaxGapUs=-1,txMaxPaceUs=0;
    int64_t txTrafficClass=-1;
    int64_t txSmoothFrames=0,txFastFrames=0,txPacingRateMbps=0,txBatchSize=0;
    int64_t txNormalDeltaFrames=0,txLargeDeltaFrames=0,txNormalDeltaMaxMbps=0,txLargeDeltaMaxMbps=0;
    Clock::time_point lastTx{},socketPressureUntil{};
    void finishBurst(bool compensateWake=false,Clock::time_point compensateUntil=Clock::time_point::max()){
        if(!burstPackets)return;
        const auto now=Clock::now();
        // Charge elapsed work inside the burst, not an additional full sleep after it.
        const auto start=burstStarted==Clock::time_point{}?now:burstStarted;
        const auto duration=std::chrono::duration_cast<Clock::duration>(std::chrono::nanoseconds(burstBytes*8000000000LL/std::max<int64_t>(1,burstRate)));
        // Recover at most one batch interval of scheduler overshoot, never
        // advance the previous schedule or save idle time as burst credit.
        const auto credit=compensateWake&&now<compensateUntil?duration:Clock::duration::zero();
        nextPacketBurst=std::max(nextPacketBurst,start-credit)+duration;
        burstBytes=0;burstPackets=0;burstRate=0;burstStarted={};
    }
    std::array<uint8_t,36> tcpHeader{};size_t headRead=0,bodyRead=0;
    Frame tcpFrame;uint32_t tcpCrc=0;Clock::time_point partial{};
    // Last TCP TX failure only; exported through existing sender stats.
    enum TcpFailure { TCP_NONE=0,TCP_DEADLINE=1,TCP_CONNECT=2,TCP_HEADER=3,TCP_BODY=4 };
    int tcpFailureStage=TCP_NONE,tcpFailureErrno=0;
    int64_t tcpBytesRemaining=-1,tcpWouldBlock=0,tcpLastPoll=-1;
    int64_t tcpOutq=-1,tcpNotSent=-1,tcpUnacked=-1,tcpProbes=-1,tcpRetransmits=-1,tcpRtoUs=-1;
    void resetTcpFailure(){
        tcpFailureStage=TCP_NONE;tcpFailureErrno=0;tcpBytesRemaining=tcpLastPoll=-1;tcpWouldBlock=0;
        tcpOutq=tcpNotSent=tcpUnacked=tcpProbes=tcpRetransmits=tcpRtoUs=-1;
    }
    // Capture the local TCP socket before close destroys the evidence. No
    // socket option changes, retries or extra system calls on successful writes.
    void snapshotTcpFailure(){
        int queued=0;
        if(ioctl(fd,SIOCOUTQ,&queued)==0)tcpOutq=queued;
#ifdef SIOCOUTQNSD
        if(ioctl(fd,SIOCOUTQNSD,&queued)==0)tcpNotSent=queued;
#endif
        struct tcp_info info{};socklen_t len=sizeof(info);
        if(getsockopt(fd,IPPROTO_TCP,TCP_INFO,&info,&len)==0&&
           len>=offsetof(struct tcp_info,tcpi_unacked)+sizeof(info.tcpi_unacked)){
            tcpUnacked=info.tcpi_unacked;tcpProbes=info.tcpi_probes;
            tcpRetransmits=info.tcpi_retransmits;tcpRtoUs=info.tcpi_rto;
        }
    }
    ~Engine(){closeFd(client);closeFd(fd);}
    bool init(){
        if(tcp&&!receiver){
            if(!hasRoute)return true;
            int probe=nonblockSocket(peer.ss_family,SOCK_STREAM);if(probe<0)return false;
            bool ok=configureRoute(probe,true);close(probe);return ok;
        }
        fd=nonblockSocket(peer.ss_family,tcp?SOCK_STREAM:SOCK_DGRAM);
        if(fd<0)return false;
        if(!configureRoute(fd,!receiver))return false;
        if(!receiver){
            // AF41: request the video access category where the Wi-Fi stack/AP honors DSCP.
            // Never require QoS support for streaming to work.
            int qos=videoQos?(34<<2):0;const int level=peer.ss_family==AF_INET?IPPROTO_IP:IPPROTO_IPV6;
            const int option=peer.ss_family==AF_INET?IP_TOS:IPV6_TCLASS;
            if(setsockopt(fd,level,option,&qos,sizeof(qos))==0){
                socklen_t len=sizeof(qos);
                if(getsockopt(fd,level,option,&qos,&len)==0)txTrafficClass=qos;
            }
            return true;
        }
        int one=1;setsockopt(fd,SOL_SOCKET,SO_REUSEADDR,&one,sizeof(one));
        if(!tcp){
            // Request a larger kernel queue for short scheduling stalls, not a playout buffer.
            int wanted=4*1024*1024;
            setsockopt(fd,SOL_SOCKET,SO_RCVBUF,&wanted,sizeof(wanted));
            socklen_t len=sizeof(receiveBuffer);
            if(getsockopt(fd,SOL_SOCKET,SO_RCVBUF,&receiveBuffer,&len)<0)receiveBuffer=-1;
#ifdef SO_RXQ_OVFL
            overflowSupported=setsockopt(fd,SOL_SOCKET,SO_RXQ_OVFL,&one,sizeof(one))==0;
#endif
#ifdef SO_TIMESTAMPNS
            timestampSupported=setsockopt(fd,SOL_SOCKET,SO_TIMESTAMPNS,&one,sizeof(one))==0;
#endif
        }
        sockaddr_storage local=peer;
        if(local.ss_family==AF_INET)reinterpret_cast<sockaddr_in*>(&local)->sin_addr.s_addr=hasRoute?reinterpret_cast<sockaddr_in*>(&localRoute)->sin_addr.s_addr:INADDR_ANY;
        else {auto* a=reinterpret_cast<sockaddr_in6*>(&local);a->sin6_addr=in6addr_any;a->sin6_scope_id=0;}
        if(bind(fd,reinterpret_cast<sockaddr*>(&local),peerLen)<0)return false;
        return !tcp||listen(fd,2)==0;
    }
    bool connectTcp(int timeoutMs=45){
        if(fd>=0)return true;
        fd=nonblockSocket(peer.ss_family,SOCK_STREAM);if(fd<0){tcpFailureErrno=errno;return false;}
        if(!configureRoute(fd,true)){tcpFailureErrno=errno;closeFd(fd);return false;}
        int r=connect(fd,reinterpret_cast<sockaddr*>(&peer),peerLen);
        if(r==0)return true;
        const int connectError=errno;
        if(connectError==EINPROGRESS){
            pollfd p{fd,POLLOUT,0};
            const int ready=poll(&p,1,timeoutMs);
            if(ready>0){
                int err=0;socklen_t n=sizeof(err);
                if(getsockopt(fd,SOL_SOCKET,SO_ERROR,&err,&n)==0){if(err==0)return true;tcpFailureErrno=err;}
                else tcpFailureErrno=errno;
            }else tcpFailureErrno=ready==0?ETIMEDOUT:errno;
        }else tcpFailureErrno=connectError;
        closeFd(fd);return false;
    }
    bool writeAll(const uint8_t* b,size_t n,Clock::time_point deadline){
        while(n&&!cancelled.load(std::memory_order_relaxed)&&Clock::now()<deadline){
            ssize_t r=send(fd,b,n,MSG_NOSIGNAL|MSG_DONTWAIT);
            if(r>0){b+=r;n-=size_t(r);continue;}
            if(r<0&&errno==EINTR)continue;
            if(r<0&&(errno==EAGAIN||errno==EWOULDBLOCK)){
                ++tcpWouldBlock;pollfd p{fd,POLLOUT,0};const int ready=poll(&p,1,2);
                tcpLastPoll=ready<0?-errno:p.revents;continue;
            }
            tcpFailureErrno=r<0?errno:0;tcpBytesRemaining=n;
            return false;
        }
        if(n){tcpFailureErrno=cancelled.load(std::memory_order_relaxed)?ECANCELED:ETIMEDOUT;tcpBytesRemaining=n;}
        return n==0;
    }
    bool sendFrame(uint32_t id,uint32_t flags,uint64_t pts,int32_t enc,const uint8_t* data,size_t n,int bitrate,int fec=3,bool adaptiveSmooth=false,int budgetUs=0,int64_t deltaWindowUntilNs=0){
        if(tcp)resetTcpFailure();
        if(cancelled.load(std::memory_order_relaxed)||!n||n>MAX_FRAME||!local_ltr_series::validFlags(flags,ltrExtended&&!tcp))return false;
        const auto started=Clock::now();
#ifdef UDPRDP_DIAGNOSTIC
        const int experiment=pframeExperiment(diagPframeMode.load(std::memory_order_relaxed),tcp,receiver,smooth,(flags&KEY)!=0,n,bitrate,fpsTuning.preflightGentleLarge);
        PframeTrace trace(experiment,n,started);
#endif
        const uint32_t checksum=crc32(data,n);
#ifdef UDPRDP_DIAGNOSTIC
        if(trace.enabled)trace.set(10,PframeTrace::us(started,Clock::now()));
#endif
        if(tcp){
            const int capUs=(flags&KEY)?150000:60000;
            const int effective=budgetUs>0?std::min(capUs,budgetUs):((flags&KEY)?120000:50000);
            const auto deadline=started+std::chrono::microseconds(effective);
            const auto left=std::chrono::duration_cast<std::chrono::milliseconds>(deadline-Clock::now()).count();
            if(left<=0){tcpFailureStage=TCP_DEADLINE;tcpFailureErrno=ETIMEDOUT;return false;}
            if(!connectTcp(int(std::min<int64_t>(45,left)))){tcpFailureStage=TCP_CONNECT;return false;}
            uint8_t b[36];p32(b,TCP_MAGIC);p32(b+4,token);p32(b+8,id);p32(b+12,flags);p64(b+16,pts);p32(b+24,uint32_t(enc));p32(b+28,uint32_t(n));p32(b+32,checksum);
            if(!writeAll(b,sizeof(b),deadline))tcpFailureStage=TCP_HEADER;
            else if(!writeAll(data,n,deadline))tcpFailureStage=TCP_BODY;
            else return true;
            snapshotTcpFailure();closeFd(fd);return false;
        }
        if(fd<0)return false;
        const int k=groupSize(flags),count=int((n+rs::SHARD-1)/rs::SHARD);
        std::array<uint8_t,HEADER> header{};
        header[0]=0x80;p32(header.data()+4,uint32_t((pts/1000)*90));p32(header.data()+8,token);
        p32(header.data()+12,id);p32(header.data()+16,uint32_t(n));p64(header.data()+20,pts);p32(header.data()+28,uint32_t(enc));
        header[34]=uint8_t(flags);p32(header.data()+36,checksum);
        const int capUs=udpSendCapUs((flags&KEY)!=0,n);
        // Only the explicit sender budget may grant a large delta extra time.
        auto deadline=started+std::chrono::microseconds(budgetUs>0?std::min(capUs,budgetUs):((flags&KEY)?120000:45000));
        // FEC policy owns the redundancy budget for both key and delta AUs.
        int parityCount=std::clamp(fec,2,3);
        const int groups=(count+k-1)/k;
        const int64_t parityPayload=int64_t(groups-1)*rs::SHARD+parityBytes(n,(groups-1)*k);
        int64_t wireBits=(int64_t(n)+int64_t(count+groups*parityCount)*HEADER+parityPayload*parityCount)*8;
        // Retain a deadline budget for large access units without extreme bursts.
        const int targetMs=(flags&KEY)?fpsTuning.keyTargetMs:fpsTuning.deltaTargetMs;
        if(previousTxPts&&pts>previousTxPts){
            const auto dt=pts-previousTxPts;
            if(dt>=7000&&dt<=60000)cadenceUs=(cadenceUs*3+int64_t(dt))/4;
        }
        previousTxPts=pts;
        const bool key=(flags&KEY)!=0;
        // On a congested path use smaller bursts for IDRs too, with a bounded
        // send budget so dependent pictures are not starved.
        const bool pressure=Clock::now()<socketPressureUntil;
        // Stable 24/25/30 fps sources have spare airtime between access units.
        // Use the source cadence rather than alternating fast/gentle bursts
        // on every link estimate. The EWMA returns to the fast path for games.
        if(cadenceUs>=fpsTuning.slowEnterUs)slowCadence=true;
        else if(cadenceUs<=fpsTuning.slowExitUs)slowCadence=false;
        const bool gentle=smooth||adaptiveSmooth||pressure||slowCadence||(key&&n>=64*1024);
#ifdef UDPRDP_DIAGNOSTIC
        // Never reduce repair on a pressure/smooth/slow path.
        if(experiment==5&&!gentle&&cadenceUs>=14000&&cadenceUs<=20000){
            parityCount=2;
            wireBits=(int64_t(n)+int64_t(count+groups*parityCount)*HEADER+parityPayload*parityCount)*8;
        }
#endif
        const int64_t fastRate=std::clamp<int64_t>(std::max(int64_t(bitrate)*4,wireBits*1000/targetMs),40000000,key?160000000:120000000);
        // Bound additional delay to a few milliseconds, even on a 24 FPS source.
        const int64_t gentleRate=std::min(fastRate,std::max(smoothRate(wireBits,bitrate,cadenceUs,key),wireBits*1000/(key?fpsTuning.gentleKeyMs:fpsTuning.gentleDeltaMs)));
        // Large IDRs aim for up to three cadence slots, without forcing a delay
        // on small frames. The pressure path still uses conservative burst caps.
        const bool largeKey=key&&n>=64*1024;
        const int64_t keySpanUs=std::clamp<int64_t>(cadenceUs*3,fpsTuning.keySpanMinUs,fpsTuning.keySpanMaxUs);
        const int64_t keyRate=std::max(int64_t(bitrate)*5/2,wireBits*1000000/keySpanUs);
        const int64_t normalRate=largeKey?std::min(fastRate,keyRate):
            ((smooth||slowCadence)?smoothRate(wireBits,bitrate,cadenceUs,key):(gentle?gentleRate:fastRate));
        // Avoid extending a large access unit beyond the deadline merely to smooth it.
        const int64_t pressureFloor=wireBits*1000/(key?45:24);
        const int64_t pressureCap=key?140000000:100000000;
        const int64_t desiredRate=pressure?std::min(fastRate,std::max(pressureFloor,std::min(normalRate,pressureCap))):normalRate;
        const bool capped=gentle && !(largeKey && !smooth && !adaptiveSmooth && !pressure && !slowCadence);
        const int deltaTarget=deltaPacingTargetMbps(key,gentle,n,bitrate,normalDeltaMbps,largeDeltaMbps);
        int floorUs=pacingFloorUs(key,capped,n,bitrate,
            n>=LARGE_DELTA_BYTES?largeDeltaMbps:normalDeltaMbps,budgetUs,cadenceUs);
        const bool budgetedLarge=!key&&n>=LARGE_DELTA_BYTES&&budgetUs>0;
        const bool cleanLarge=budgetedLarge&&!gentle;
        // Android System.nanoTime and native steady_clock share CLOCK_MONOTONIC.
        // This is an immutable admission timestamp, not a new native timer.
        const auto deltaWindowEnd=Clock::time_point(std::chrono::duration_cast<Clock::duration>(
            std::chrono::nanoseconds(deltaWindowUntilNs)));
        const bool windowNormal=deltaWindowUntilNs!=0&&started<deltaWindowEnd&&
            normalWindowWake(key,gentle,n,bitrate,normalDeltaMbps,largeDeltaMbps,budgetUs,cadenceUs);
        const auto paceNow=Clock::now();
        const auto remainingUs=std::chrono::duration_cast<std::chrono::microseconds>(deadline-paceNow).count();
        const auto debtUs=std::max<int64_t>(0,std::chrono::duration_cast<std::chrono::microseconds>(nextPacketBurst-paceNow).count());
        // The existing window timestamp is passed only for already queued deltas.
        // On the clean 60 FPS AUTO path, drain that backlog in half a source slot.
        const bool drainWindow=windowNormal&&fpsTuning.preflightGentleLarge&&paceNow<deltaWindowEnd;
        if(drainWindow)floorUs=std::min(floorUs,int(cadenceUs/2));
        // Include elapsed CRC/setup and prior pacing debt, including in the AUTO ceiling.
        if(cleanLarge||drainWindow)floorUs=int(std::max<int64_t>(1,std::min<int64_t>(floorUs,remainingUs-debtUs-2000)));
        int largeDeadlineUs=autoLargeDeltaDeadlineUs(key,gentle,n,bitrate,largeDeltaMbps,budgetUs,cadenceUs);
        if(largeDeadlineUs>0&&fpsTuning.preflightGentleLarge)largeDeadlineUs=std::min(largeDeadlineUs,floorUs);
        int64_t rate=boundedPacingRate(desiredRate,wireBits,bitrate,key,capped,deltaTarget,floorUs,largeDeadlineUs);
        size_t batchLimit=(gentle||n>=64*1024||bitrate<=16000000)?4:TX_BATCH;
#ifdef UDPRDP_DIAGNOSTIC
        const bool eligibleExperiment=cleanLarge&&cadenceUs>=14000&&cadenceUs<=20000;
        if(eligibleExperiment&&experiment==1)batchLimit=2;
        if(eligibleExperiment&&experiment==2)batchLimit=TX_BATCH;
        if(eligibleExperiment&&experiment==3){
            // Pace to the real remaining budget, rather than always chasing one slot.
            // Keep the existing fast ceiling and 2ms setup/scheduler reserve.
            const int64_t usable=std::max<int64_t>(1,remainingUs-debtUs-2000);
            const int64_t target=(wireBits*1000000+usable-1)/usable;
            rate=std::clamp<int64_t>(std::max<int64_t>(50000000,target),50000000,120000000);
        }
        if(trace.enabled){
            trace.set(2,wireBits);trace.set(3,rate);trace.set(4,remainingUs);trace.set(5,debtUs);
            trace.set(6,PframeTrace::us(started,paceNow));trace.set(15,parityCount);trace.set(16,int64_t(batchLimit));
            trace.set(19,eligibleExperiment?1:0);
        }
#endif
        if(!key){
            if(n>=LARGE_DELTA_BYTES){txLargeDeltaFrames++;txLargeDeltaMaxMbps=std::max(txLargeDeltaMaxMbps,rate/1000000);}
            else {txNormalDeltaFrames++;txNormalDeltaMaxMbps=std::max(txNormalDeltaMaxMbps,rate/1000000);}
        }
        // An adaptive/pressure-limited large P on the 60 FPS native path
        // must also fit its selected rate. Do not start a doomed partial AU.
        // Leave explicit smooth, slow source cadence and 30 FPS unchanged.
        if((cleanLarge||(budgetedLarge&&fpsTuning.preflightGentleLarge&&!smooth&&!slowCadence))&&
            !largeDeltaFits(wireBits,rate,remainingUs,debtUs,int(batchLimit))){
#ifdef UDPRDP_DIAGNOSTIC
            trace.set(17,1); // preflight rejection
#endif
            return false;
        }
        // Large access units otherwise monopolize a burst of Wi-Fi airtime.
        // Keep the existing deadline/FEC and interleave audio-friendly
        // four-datagram batches on large frames as well as pressure events.
        if(gentle)txSmoothFrames++;else txFastFrames++;
        txPacingRateMbps=rate/1000000;txBatchSize=batchLimit;
        std::array<std::array<uint8_t,HEADER>,TX_BATCH> batch{};
        std::array<rs::Shard,TX_BATCH> parityScratch;
        std::array<std::array<iovec,2>,TX_BATCH> vectors{};
        std::array<mmsghdr,TX_BATCH> messages{};
        // Invariant scatter/gather descriptors are set once per access unit.
        // Payload lengths and RTP sequence remain per datagram.
        for(size_t i=0;i<TX_BATCH;i++){
            vectors[i][0]={batch[i].data(),HEADER};
            messages[i].msg_hdr.msg_name=&peer;
            messages[i].msg_hdr.msg_namelen=peerLen;
            messages[i].msg_hdr.msg_iov=vectors[i].data();
            messages[i].msg_hdr.msg_iovlen=2;
        }
        size_t used=0;
        // Reuse the large-AU preflight after an actual socket-pressure transition.
        // Track only successfully submitted wire bytes; no extra buffer or queue.
        const bool pressurePreflight=budgetedLarge&&fpsTuning.preflightGentleLarge&&!smooth&&!slowCadence&&
            largeDeltaMbps==0&&bitrate>0&&bitrate<=16000000&&cadenceUs>=14000&&cadenceUs<=20000;
        int64_t remainingWireBits=wireBits;
        auto flush=[&](){
            if(!used)return true;
            const auto before=Clock::now();
            const bool heldPressure=before<socketPressureUntil;
            const int64_t pressureRate=heldPressure?std::min(rate,boundedPacingRate(rate,wireBits,bitrate,key,true)):rate;
            // Do not wait out a doomed AU when the real pressure hold spans its
            // entire remaining deadline. The original IDR recovery owns failure.
            if(pressurePreflight&&heldPressure&&socketPressureUntil>=deadline&&
                !largeDeltaFits(remainingWireBits,pressureRate,
                    std::chrono::duration_cast<std::chrono::microseconds>(deadline-before).count(),
                    std::max<int64_t>(0,std::chrono::duration_cast<std::chrono::microseconds>(nextPacketBurst-before).count()),int(std::min<size_t>(4,batchLimit))))
                return false;
            const bool waited=nextPacketBurst>before;
            if(waited)std::this_thread::sleep_until(std::min(nextPacketBurst,deadline));
            const auto begin=Clock::now();
#ifdef UDPRDP_DIAGNOSTIC
            if(trace.enabled&&waited)trace.add(7,PframeTrace::us(before,begin));
#endif
            txMaxPaceUs=std::max<int64_t>(txMaxPaceUs,std::chrono::duration_cast<std::chrono::microseconds>(begin-before).count());
            if(begin>=deadline)return false;
            burstRate=Clock::now()<socketPressureUntil?pressureRate:rate;burstStarted=begin;
            size_t done=0;
            auto progressAt=begin;
            const auto stallLimit=key?30ms:18ms;
            while(done<used&&!cancelled.load(std::memory_order_relaxed)&&Clock::now()<deadline){
                const size_t attempt=Clock::now()<socketPressureUntil?std::min<size_t>(4,used-done):used-done;
#ifdef UDPRDP_DIAGNOSTIC
                const auto callStart=trace.enabled?Clock::now():Clock::time_point{};
#endif
                const int sent=sendmmsg(fd,messages.data()+done,unsigned(attempt),MSG_DONTWAIT|MSG_NOSIGNAL);
#ifdef UDPRDP_DIAGNOSTIC
                const int sendErrno=errno;
                if(trace.enabled){trace.add(8,PframeTrace::us(callStart,Clock::now()));trace.add(11,1);errno=sendErrno;}
#endif
                txCalls++;
                if(sent>0){
                    if(size_t(sent)<attempt){txPartial++;socketPressureUntil=Clock::now()+500ms;
#ifdef UDPRDP_DIAGNOSTIC
                        trace.add(13,1);
#endif
                    }
                    const auto now=Clock::now();
                    if(lastTx!=Clock::time_point{})txMaxGapUs=std::max<int64_t>(txMaxGapUs,std::chrono::duration_cast<std::chrono::microseconds>(now-lastTx).count());
                    lastTx=now;progressAt=now;txDatagrams+=sent;
                    for(int i=0;i<sent;i++){burstBytes+=vectors[done+i][0].iov_len+vectors[done+i][1].iov_len;burstPackets++;}
                    done+=size_t(sent);
#ifdef UDPRDP_DIAGNOSTIC
                    trace.add(20,sent);
#endif
                    // A partial batch is backpressure, not permission to rush
                    // the remainder. Preserve the existing AU deadline.
                    if(done<used && size_t(sent)<attempt)
                        std::this_thread::sleep_until(std::min(deadline,Clock::now()+200us));
                    continue;
                }
                if(sent<0&&errno==EINTR)continue;
                if(sent<0&&(errno==EAGAIN||errno==EWOULDBLOCK||errno==ENOBUFS)){
                    const int err=errno;txBlocked++;socketPressureUntil=Clock::now()+500ms;
#ifdef UDPRDP_DIAGNOSTIC
                    trace.add(12,1);
#endif
                    // A blocked socket must not monopolize the only TX worker.
                    if(Clock::now()-progressAt>=stallLimit)break;
                    pollfd p{fd,POLLOUT,0};const int ready=poll(&p,1,1);
                    // ENOBUFS may report POLLOUT immediately despite driver pressure.
                    if(ready>0)std::this_thread::sleep_for(err==ENOBUFS?200us:100us);
                    continue;
                }
                break;
            }
            const bool ok=done==used;
            if(pressurePreflight)remainingWireBits-=int64_t(burstBytes)*8;
#ifdef UDPRDP_DIAGNOSTIC
            trace.add(14,int64_t(burstBytes));
#endif
            // Compensate actual scheduled waits for clean large P frames,
            // including diagnostic targets. Never advance the prior schedule.
            // Partial/blocked batches retain conservative pacing.
            finishBurst(ok && waited && (cleanLarge||windowNormal) && Clock::now()>=socketPressureUntil
#ifdef UDPRDP_DIAGNOSTIC
                && !(experiment==4&&eligibleExperiment)
#endif
                ,
                cleanLarge?Clock::time_point::max():deltaWindowEnd);
            used=0;return ok;
        };
        auto emit=[&](int index,int parity,const uint8_t* b,size_t len){
            if(cancelled.load(std::memory_order_relaxed)||Clock::now()>=deadline)return false;
            auto& packet=batch[used];memcpy(packet.data(),header.data(),HEADER);
            packet[1]=uint8_t(96|(index==count-1&&!parity?128:0));p16(packet.data()+2,seq++);
            p16(packet.data()+32,uint16_t(index));packet[35]=uint8_t(parity);
            // Source data stays valid for the synchronous send. Parity lives
            // on a per-batch scratch slot, since an interleave window may end.
            if(parity){memcpy(parityScratch[used].data(),b,len);b=parityScratch[used].data();}
            vectors[used][1]={const_cast<uint8_t*>(b),len};
            messages[used].msg_len=0;
            return ++used<batchLimit||flush();
        };
        constexpr int depth=6;
        for(int window=0;window<count;window+=k*depth){
            int lanes=std::min(depth,(count-window+k-1)/k);
            std::array<rs::Shard,depth> p{},q{},r{};
            for(int i=0;i<k;i++)for(int l=0;l<lanes;l++){
                int index=window+l*k+i;if(index>=count)continue;
                size_t offset=size_t(index)*rs::SHARD,len=std::min(rs::SHARD,n-offset);
#ifdef UDPRDP_DIAGNOSTIC
                const auto fecStart=trace.enabled?Clock::now():Clock::time_point{};
#endif
                rs::accumulate(p[l],q[l],data+offset,len,i,parityCount==3?&r[l]:nullptr);
#ifdef UDPRDP_DIAGNOSTIC
                if(trace.enabled)trace.add(9,PframeTrace::us(fecStart,Clock::now()));
#endif
                if(!emit(index,0,data+offset,len))return false;
            }
            for(int parity=1;parity<=parityCount;parity++)for(int l=0;l<lanes;l++){
                const auto& shard=(parity==1?p[l]:parity==2?q[l]:r[l]);
                if(!emit(window+l*k,parity,shard.data(),parityBytes(n,window+l*k)))return false;
            }
        }
        const bool sent=flush();
#ifdef UDPRDP_DIAGNOSTIC
        if(sent)trace.set(17,2); // complete AU submitted to socket
#endif
        return sent;
    }
    void ingest(const uint8_t* b,size_t n,int64_t kernelUs=0){
        if(n<HEADER||b[0]!=0x80||(b[1]&127)!=96||u32(b+8)!=token){invalid++;return;}
        uint32_t id=u32(b+12),total=u32(b+16),flags=b[34];
        uint64_t pts=u64(b+20);int32_t enc=int32_t(u32(b+28));int idx=u16(b+32),parity=b[35];uint32_t checksum=u32(b+36);
        if(!total||total>MAX_FRAME||!local_ltr_series::validFlags(flags,ltrExtended&&!tcp)||parity>3){invalid++;return;}
        int count=int((total+rs::SHARD-1)/rs::SHARD),k=groupSize(flags);
        if(idx>=count||(parity&&idx%k)||n!=HEADER+parityBytes(total,idx)){invalid++;return;}
#ifdef UDPRDP_DIAGNOSTIC
        if(diag_impairment::drop(impairmentMode(),u16(b+2),id,(flags&KEY)!=0,parity)){diagDropped.fetch_add(1,std::memory_order_relaxed);return;}
#endif
        observePacket(u16(b+2),n,kernelUs);
        if(!haveExpected){expected=id;haveExpected=true;}
        if(delta(id,expected)<0){
            // Normal tail parity for a delivered frame is not a late lost frame.
            for(auto& skip:skippedIds)if(skip.valid&&skip.id==id){
                lateSkippedPackets++;if(!skip.seen){skip.seen=true;lateSkippedFrames++;recentLate=Clock::now();}break;
            }
            return;
        }
        // A distance in frame IDs is not the number of buffered frames.
        // Never clear complete successors just because a gap spans eight IDs.
        // receiveUdp calls nextFrame after each packet, keeping this map bounded.
        auto it=pending.find(id);
        if(it==pending.end()){
            size_t occupied=0;
            for(const auto& item:pending) {
                occupied+=item.second->reservedBytes();
                if(item.second->verifiedFrame)occupied+=item.second->verifiedFrame->data.capacity();
            }
            const size_t needed=size_t(count)*sizeof(rs::Shard)+size_t((count+k-1)/k)*sizeof(Group);
            // Bound in-flight assemblies even within a large receive batch.
            if(pending.size()>=MAX_PENDING_FRAMES || needed>MAX_PENDING_BYTES || occupied>MAX_PENDING_BYTES-needed){memoryPressure=true;return;}
            auto p=acquirePending(id,flags,total,pts,enc,checksum);
            if(p->reservedBytes()>MAX_PENDING_BYTES-occupied){memoryPressure=true;return;}
            it=pending.emplace(id,std::move(p)).first;
        }
        pendingMax=std::max<int64_t>(pendingMax,pending.size());
        auto& f=*it->second;
        if(f.total!=total||f.flags!=flags||f.pts!=pts||f.enc!=enc||f.crc!=checksum){invalid++;return;}
        if(!f.complete()) {
            const auto now=Clock::now();
            // A readable socket can finish a batch after the last idle expiry check.
            if(f.tailAfter>0ms&&now-f.first>tailLimit())return;
            const int before=f.received;f.last=now;
            repaired+=f.add(idx,parity,b+HEADER,n-HEADER);
            if(f.received>before)f.lastProgress=f.last;
        }
    }
    std::unique_ptr<Frame> nextFrame(bool allowSkip=true,bool queuedDatagrams=false){
        if(!haveExpected)return nullptr;
        auto it=pending.find(expected);
        if(it!=pending.end()&&it->second->complete()){
            const bool preverified=bool(it->second->verifiedFrame);
            auto f=preverified?std::move(it->second->verifiedFrame):std::make_unique<Frame>(it->second->finish(std::move(rxScratch)));
            const bool good=preverified||crc32(f->data.data(),f->data.size())==it->second->crc;
            assemblyMaxUs=std::max<int64_t>(assemblyMaxUs,std::chrono::duration_cast<std::chrono::microseconds>(Clock::now()-it->second->first).count());
            if(good) {
                const auto sample=std::chrono::duration_cast<std::chrono::microseconds>(it->second->last-it->second->first).count();
                const auto bounded=std::clamp<int64_t>(sample,0,80000);
                assemblyEwmaUs=assemblySamples==0?bounded:(assemblyEwmaUs*7+bounded)/8;
                if(assemblySamples<1000)assemblySamples++;
            }
            if(!good)chargeTailWait(*it->second,Clock::now());
            retirePending(it);expected++;gap={};
            if(!good){invalid++;losses++;crcFailed++;rememberSkip(f->id,1);recycleFrame(std::move(f));return nextFrame(allowSkip,queuedDatagrams);}
            if(lastDeliveredPts && delta(f->id,lastDeliveredId)==1 && f->pts>lastDeliveredPts){
                const auto dt=f->pts-lastDeliveredPts;
                if(dt>=5000&&dt<=90000){
                    rxCadenceUs=cadenceSamples?(rxCadenceUs*7+int64_t(dt))/8:int64_t(dt);
                    if(cadenceSamples<1000)cadenceSamples++;
                }
            }
            lastDeliveredPts=f->pts;lastDeliveredId=f->id;
            if(firstDelivered<0)firstDelivered=f->id;
            lastDelivered=f->id;memoryPressure=false;return f;
        }
        auto best=pending.end();
        const bool startGap=gap==Clock::time_point{};
        for(auto p=pending.begin();p!=pending.end();++p){
            if(delta(p->first,expected)<=0)continue;
            if(best==pending.end()||delta(p->first,best->first)<0)best=p;
            // Keep ID order for delivery, but age a new hole from the oldest
            // evidence of a successor, not the most recently arrived nearest ID.
            if(startGap&&(gap==Clock::time_point{}||p->second->first<gap))gap=p->second->first;
        }
        auto now=Clock::now();
        const auto grace=queuedDatagrams?QUEUED_DATAGRAM_GRACE:0ms;
        // A complete, CRC-verified random-access picture is a safe recovery
        // point. Preserve contiguous references first and drain queued data
        // before skipping an older hole; never skip to an unverified key.
        if(allowSkip && best!=pending.end()){
            auto key=pending.end();
            for(auto q=pending.begin();q!=pending.end();++q){
                if(delta(q->first,expected)<=0 || !(q->second->flags&KEY) || !q->second->complete())continue;
                // A sender-declared chain reset makes the missing references
                // irrelevant. Still drain queued datagrams before jumping.
                const bool explicitReset=(q->second->flags&DISCONTINUITY)&&!queuedDatagrams;
                if(!explicitReset && now-gap<20ms+grace)continue;
                if(key!=pending.end()&&delta(q->first,key->first)>=0)continue;
                // Verify contiguous shard storage before allocating an AU. Only the
                // selected recovery key needs to be copied into a Frame.
                const auto* raw=reinterpret_cast<const uint8_t*>(q->second->data.data());
                if(crc32(raw,q->second->total)==q->second->crc){
                    // Retain only the chosen verified picture, not every candidate.
                    if(key!=pending.end())key->second->verifiedFrame.reset();
                    key=q;
                }
            }
            if(key!=pending.end()){
                key->second->verifiedFrame=std::make_unique<Frame>(key->second->finish(std::move(rxScratch)));
                const uint32_t id=key->first;
                const int skipped=delta(id,expected);
                int complete=0,partial=0;
                for(auto q=pending.begin();q!=pending.end();){
                    if(delta(q->first,expected)>=0&&delta(q->first,id)<0){
                        if(q->second->complete())complete++;
                        else{partial++;missingShards+=q->second->count-q->second->received;}
                        q=retirePending(q);
                    }else ++q;
                }
                rememberSkip(expected,skipped);
                losses+=skipped-complete;partialExpired+=partial;
                missingSkipped+=skipped-complete-partial;
                dependencyDiscard+=complete;fastRecovery++;
                expected=id;gap={};
                return nextFrame(allowSkip,queuedDatagrams);
            }
        }
        // Exact negotiated sender discard only: never bypass a partial AU,
        // an additional real loss, or a complete predecessor. Verify payload CRC.
        if(allowSkip && it==pending.end() && best!=pending.end() && best->second->complete() &&
           !(best->second->flags&(KEY|CONFIG|DISCONTINUITY)) && lastDeliveredPts){
            bool exact=local_ltr_series::matches(ltrExtended,best->second->flags,lastDeliveredId,expected,best->first);
#ifdef UDPRDP_DIAGNOSTIC
            exact=exact||hasExactLocalSeries(token,lastDeliveredId,expected,best->first,now);
#endif
            const auto* raw=reinterpret_cast<const uint8_t*>(best->second->data.data());
            if(exact&&crc32(raw,best->second->total)==best->second->crc){
                best->second->verifiedFrame=std::make_unique<Frame>(best->second->finish(std::move(rxScratch)));
                const uint32_t next=best->first;
                const int skipped=delta(next,expected);
                rememberSkip(expected,skipped);losses+=skipped;missingSkipped+=skipped;
                expected=next;gap={};memoryPressure=false;
                return nextFrame(allowSkip,queuedDatagrams);
            }
        }
        // On a measured high-cadence stream, several complete successors
        // with no progress at the hole indicate a growing latency backlog.
        // Leave the normal long recovery window intact for sparse/video and
        // progressing/key assemblies.
        int readySuccessors=0;
        if(cadenceSamples>=12&&rxCadenceUs>=5000&&rxCadenceUs<=22000&&pending.size()>=3){
            for(const auto& q:pending)if(delta(q.first,expected)>0&&q.second->complete()&&++readySuccessors>=4)break;
        }
        const bool highCadence=readySuccessors>=3;
        const auto partialLimit=it!=pending.end() ?
            ((highCadence&&!(it->second->flags&KEY)&&now-it->second->lastProgress>12ms)?
                std::min(partialWait(*it->second,now),readySuccessors>=4?40ms:45ms):partialWait(*it->second,now)):0ms;
        bool expired=it!=pending.end()&&now-it->second->first>partialLimit+grace;
        if(allowSkip&&it!=pending.end()){
            auto& f=*it->second;
            // Only defer an actual isolated expiry. A successor or pressure ends the
            // extension. Neither progress nor queued datagrams renew its deadline.
            if(expired&&f.tailAfter==0ms&&best==pending.end()&&canWaitForTail(f)&&now-f.first<tailLimit())
                f.tailAfter=partialLimit+grace;
            if(f.tailAfter>0ms)
                expired=best!=pending.end()||memoryPressure||now-f.first>=tailLimit();
        }
        // A confirmed >=100 ms kernel silence followed by a forward RTP hole
        // is not ordinary reordering. Still allow a bounded catch-up window.
        const bool blackoutGap=lastBlackout!=Clock::time_point{}&&gap>=lastBlackout&&gap-lastBlackout<=35ms;
        const auto missingWait=blackoutGap?12ms:(highCadence?
            std::min(recoveryWait(false,true,now),readySuccessors>=4?40ms:45ms):recoveryWait(false,true,now));
        const bool gapExpired=it==pending.end()&&best!=pending.end()&&now-gap>missingWait+grace;
        // The map is bounded by the number of assemblies, not the numerical ID
        // distance. Under pressure skip only to the oldest available successor;
        // retain all other assemblies, including complete reference pictures.
        const bool pressure=(pending.size()>=MAX_PENDING_FRAMES||memoryPressure)&&best!=pending.end();
        if(pressure||(allowSkip&&(expired||gapExpired))){
            const bool partial=it!=pending.end();
            const uint32_t next=best!=pending.end()?best->first:expected+1;
            const int skipped=delta(next,expected);
            rememberSkip(expected,skipped);
            if(partial){
                chargeTailWait(*it->second,now);
                missingShards+=it->second->count-it->second->received;retirePending(it);
            }
            if(pressure&&!(allowSkip&&(expired||gapExpired)))windowSkipped+=skipped;
            else{
                if(partial)partialExpired++;
                missingSkipped+=skipped-(partial?1:0);
            }
            expected=next;gap={};losses+=skipped;memoryPressure=false;
            // Do not turn a non-expiring drain pass into an expiring pass.
            return nextFrame(allowSkip,queuedDatagrams);
        }
        return nullptr;
    }
    std::unique_ptr<Frame> receiveUdp(){
        if(cancelled.load(std::memory_order_relaxed))return nullptr;
        if(auto f=nextFrame(false))return f;
        pollfd p{fd,POLLIN,0};if(poll(&p,1,2)<=0)return nextFrame();
        auto deadline=Clock::now()+3ms;
        // Read a burst with one syscall; process every dequeued datagram before
        // returning a frame. Unprocessed entries would otherwise be lost.
        struct Datagram {
            std::array<uint8_t,1351> bytes;
            sockaddr_storage from;
            iovec iov;
            alignas(cmsghdr) std::array<uint8_t,CMSG_SPACE(sizeof(uint32_t))+CMSG_SPACE(sizeof(timespec))> control;
        };
        std::array<Datagram,RX_BATCH> batch;
        std::array<mmsghdr,RX_BATCH> messages{};
        for(int i=0;i<256 && Clock::now()<deadline;){
            for(size_t j=0;j<RX_BATCH;j++){
                auto& d=batch[j];auto& m=messages[j];
                d.iov={d.bytes.data(),d.bytes.size()};
                m={};m.msg_hdr.msg_name=&d.from;m.msg_hdr.msg_namelen=sizeof(d.from);
                m.msg_hdr.msg_iov=&d.iov;m.msg_hdr.msg_iovlen=1;
                m.msg_hdr.msg_control=d.control.data();m.msg_hdr.msg_controllen=d.control.size();
            }
            int n=recvmmsg(fd,messages.data(),RX_BATCH,MSG_DONTWAIT,nullptr);
            if(n<0&&errno==EINTR)continue;
            if(n<=0)break;
            i+=n;
            if(n==int(RX_BATCH))fullRxBatches++;
#ifdef UDPRDP_DIAGNOSTIC
            const int mode=impairmentMode();
            const auto serial=++diagBatch;
            const bool reorder=diag_impairment::reorder(mode,serial,n);
            if(reorder)diagReordered.fetch_add(1,std::memory_order_relaxed);
            if(diag_impairment::stall(mode,serial)){diagStalled.fetch_add(1,std::memory_order_relaxed);std::this_thread::sleep_for(8ms);}
            for(int order=0;order<n;order++){
                const int j=reorder && order<2?1-order:order;
#else
            for(int j=0;j<n;j++){
#endif
                auto& d=batch[j];auto& m=messages[j];
                int64_t kernelUs=0;
                for(auto* h=CMSG_FIRSTHDR(&m.msg_hdr);h;h=CMSG_NXTHDR(&m.msg_hdr,h)){
                    if(h->cmsg_level!=SOL_SOCKET)continue;
#ifdef SO_RXQ_OVFL
                    if(overflowSupported&&h->cmsg_type==SO_RXQ_OVFL&&h->cmsg_len>=CMSG_LEN(sizeof(uint32_t))){
                        uint32_t value;memcpy(&value,CMSG_DATA(h),sizeof(value));
                        socketDrops+=uint32_t(value-lastOverflow);lastOverflow=value;
                    }
#endif
#ifdef SO_TIMESTAMPNS
                    if(timestampSupported&&h->cmsg_type==SO_TIMESTAMPNS&&h->cmsg_len>=CMSG_LEN(sizeof(timespec))){
                        timespec ts{};memcpy(&ts,CMSG_DATA(h),sizeof(ts));
                        kernelUs=int64_t(ts.tv_sec)*1000000+ts.tv_nsec/1000;
                    }
#endif
                }
                if((m.msg_hdr.msg_flags&MSG_TRUNC)||!sameHost(d.from,peer)){invalid++;continue;}
                packets++;ingest(d.bytes.data(),m.msg_len,kernelUs);
            }
            if(auto f=nextFrame(false))return f;
        }
        // A time/packet budget can end while the missing shard is already in
        // the kernel queue. Give it a small bounded grace, never an unbounded wait.
        pollfd queued{fd,POLLIN,0};
        const bool backlog=poll(&queued,1,0)>0&&(queued.revents&POLLIN);
        return nextFrame(true,backlog);
    }
    void resetClient(bool loss){
        closeFd(client);headRead=bodyRead=0;tcpFrame={};partial={};if(loss)losses++;
    }
    std::unique_ptr<Frame> receiveTcp(){
        if(cancelled.load(std::memory_order_relaxed))return nullptr;
        if(client<0){
            pollfd p{fd,POLLIN,0};if(poll(&p,1,2)<=0)return nullptr;
            sockaddr_storage from{};socklen_t len=sizeof(from);
            int c=accept(fd,reinterpret_cast<sockaddr*>(&from),&len);
            if(c<0)return nullptr;
            if(!sameHost(from,peer)||fcntl(c,F_SETFL,fcntl(c,F_GETFL,0)|O_NONBLOCK)<0){close(c);return nullptr;}
            client=c;fcntl(client,F_SETFD,FD_CLOEXEC);int size=64*1024;setsockopt(client,SOL_SOCKET,SO_RCVBUF,&size,sizeof(size));
        }
        pollfd p{client,POLLIN,0};const int ready=poll(&p,1,2);
        // An expired partial AU must not become valid just because the
        // remaining bytes are now readable.
        if(partial!=Clock::time_point{}&&Clock::now()-partial>150ms){resetClient(true);return nullptr;}
        if(ready<=0)return nullptr;
        auto deadline=Clock::now()+3ms;
        while(Clock::now()<deadline){
            bool header=headRead<tcpHeader.size();
            uint8_t* dst=header?tcpHeader.data()+headRead:tcpFrame.data.data()+bodyRead;
            size_t remain=header?tcpHeader.size()-headRead:tcpFrame.data.size()-bodyRead;
            ssize_t n=recv(client,dst,remain,MSG_DONTWAIT);
            if(n==0){resetClient(true);return nullptr;}
            if(n<0){if(errno==EAGAIN||errno==EWOULDBLOCK||errno==EINTR)return nullptr;resetClient(true);return nullptr;}
            const auto receivedAt=Clock::now();
            if(partial==Clock::time_point{})partial=receivedAt;
            else if(receivedAt-partial>150ms){resetClient(true);return nullptr;}
            if(header){
                headRead+=size_t(n);if(headRead<tcpHeader.size())continue;
                auto* b=tcpHeader.data();uint32_t size=u32(b+28),flags=u32(b+12);
                if(u32(b)!=TCP_MAGIC||u32(b+4)!=token||!size||size>MAX_FRAME||(flags&~(KEY|CONFIG|DISCONTINUITY))){invalid++;resetClient(true);return nullptr;}
                tcpFrame.id=u32(b+8);tcpFrame.flags=flags|END;tcpFrame.pts=u64(b+16);tcpFrame.enc=int32_t(u32(b+24));tcpFrame.data.resize(size);tcpCrc=u32(b+32);
            }else{
                bodyRead+=size_t(n);
                if(bodyRead==tcpFrame.data.size()){
                    auto f=std::make_unique<Frame>(std::move(tcpFrame));
                    f->firstPacket=partial;headRead=bodyRead=0;partial={};packets++;
                    if(crc32(f->data.data(),f->data.size())!=tcpCrc){invalid++;resetClient(true);return nullptr;}
                    if(haveExpected&&f->id!=expected)losses++;
                    expected=f->id+1;haveExpected=true;return f;
                }
            }
        }
        if(partial!=Clock::time_point{}&&Clock::now()-partial>150ms)resetClient(true);
        return nullptr;
    }
};
Engine* engine(jlong h){return reinterpret_cast<Engine*>(static_cast<intptr_t>(h));}
}
#ifdef UDPRDP_DIAGNOSTIC
extern "C" JNIEXPORT void JNICALL Java_com_udprdp_codecprobe_DiagnosticImpairment_setMode(JNIEnv*,jclass,jint mode){
    diagMode.store(std::clamp<int>(mode,0,4),std::memory_order_relaxed);
}
extern "C" JNIEXPORT void JNICALL Java_com_udprdp_codecprobe_DiagnosticImpairment_setPframeMode(JNIEnv*,jclass,jint mode){
    diagPframeMode.store(std::clamp<int>(mode,-1,5),std::memory_order_relaxed);
}
extern "C" JNIEXPORT void JNICALL Java_com_udprdp_codecprobe_DiagnosticImpairment_publishLocalSeries(JNIEnv*,jclass,jint token,jint before,jint after,jint count,jint ttlMs){
    std::lock_guard<std::mutex> lock(diagSeriesMutex);
    diagSeries={uint32_t(token),uint32_t(before),uint32_t(after),int(count),Clock::now()+std::chrono::milliseconds(std::clamp<int>(ttlMs,0,120))};
}
extern "C" JNIEXPORT void JNICALL Java_com_udprdp_codecprobe_DiagnosticImpairment_clearLocalSeries(JNIEnv*,jclass){
    std::lock_guard<std::mutex> lock(diagSeriesMutex);diagSeries={};
}
extern "C" JNIEXPORT jlongArray JNICALL Java_com_udprdp_codecprobe_DiagnosticImpairment_takePframeTrace(JNIEnv* env,jclass){
    jlongArray out=env->NewLongArray(diagPframeTrace.size());
    if(out){std::array<jlong,21> values{};std::copy(diagPframeTrace.begin(),diagPframeTrace.end(),values.begin());
        env->SetLongArrayRegion(out,0,values.size(),values.data());}
    diagPframeTrace.fill(0);return out;
}
extern "C" JNIEXPORT jlongArray JNICALL Java_com_udprdp_codecprobe_DiagnosticImpairment_takeCounters(JNIEnv* env,jclass){
    jlongArray result=env->NewLongArray(3);if(!result)return nullptr;
    const jlong values[3]={jlong(diagDropped.exchange(0)),jlong(diagReordered.exchange(0)),jlong(diagStalled.exchange(0))};
    env->SetLongArrayRegion(result,0,3,values);return result;
}
#endif
extern "C" JNIEXPORT jlong JNICALL Java_com_udprdp_common_NativeVideo_openNative(JNIEnv* env,jclass,jbyteArray address,jint port,jint token,jboolean tcp,jboolean receiver,jboolean videoQos,jboolean smooth,jbyteArray local,jstring iface,jint normalDeltaMbps,jint largeDeltaMbps,jint fps,jboolean ltrExtended){
    try{
        auto e=std::make_unique<Engine>(fps);e->token=uint32_t(token);e->tcp=tcp;e->receiver=receiver;e->smooth=smooth;e->videoQos=videoQos&&!smooth;e->ltrExtended=ltrExtended&&!tcp;
        e->setDeltaPacing(normalDeltaMbps,largeDeltaMbps);
        jsize size=env->GetArrayLength(address);
        if(size==4){auto* a=reinterpret_cast<sockaddr_in*>(&e->peer);a->sin_family=AF_INET;a->sin_port=htons(uint16_t(port));env->GetByteArrayRegion(address,0,4,reinterpret_cast<jbyte*>(&a->sin_addr));e->peerLen=sizeof(*a);}
        else if(size==16){auto* a=reinterpret_cast<sockaddr_in6*>(&e->peer);a->sin6_family=AF_INET6;a->sin6_port=htons(uint16_t(port));env->GetByteArrayRegion(address,0,16,reinterpret_cast<jbyte*>(&a->sin6_addr));e->peerLen=sizeof(*a);}
        else return 0;
        if(local){
            if(size!=4 || env->GetArrayLength(local)!=4)return 0;
            auto* a=reinterpret_cast<sockaddr_in*>(&e->localRoute);a->sin_family=AF_INET;
            env->GetByteArrayRegion(local,0,4,reinterpret_cast<jbyte*>(&a->sin_addr));e->hasRoute=true;
        }
        if(iface){const char* name=env->GetStringUTFChars(iface,nullptr);if(!name)return 0;e->routeInterface=name;env->ReleaseStringUTFChars(iface,name);}
        if(!e->init())return 0;
        return jlong(reinterpret_cast<intptr_t>(e.release()));
    }catch(...){return 0;}
}
extern "C" JNIEXPORT void JNICALL Java_com_udprdp_common_NativeVideo_setDeltaPacingNative(JNIEnv*,jclass,jlong handle,jint normal,jint large){
    if(auto* e=engine(handle))e->setDeltaPacing(normal,large);
}
extern "C" JNIEXPORT jboolean JNICALL Java_com_udprdp_common_NativeVideo_pinNative(JNIEnv* env,jclass,jint fd,jstring iface){
    if(fd<0 || !iface)return JNI_FALSE;
    const char* name=env->GetStringUTFChars(iface,nullptr);if(!name)return JNI_FALSE;
    bool ok=pinInterface(fd,name);env->ReleaseStringUTFChars(iface,name);return ok?JNI_TRUE:JNI_FALSE;
}
extern "C" JNIEXPORT jboolean JNICALL Java_com_udprdp_common_NativeVideo_sendNative(JNIEnv* env,jclass,jlong handle,jint id,jint flags,jlong pts,jint enc,jbyteArray bytes,jint bitrate,jint fec,jboolean adaptiveSmooth){
    auto* e=engine(handle);if(!e)return JNI_FALSE;
    jsize n=env->GetArrayLength(bytes);if(n<=0||size_t(n)>MAX_FRAME)return JNI_FALSE;
    // One JNI copy per access unit, no pinning of the Java heap during socket writes.
    try{
        auto& data=e->txScratch;data.resize(size_t(n));
        env->GetByteArrayRegion(bytes,0,n,reinterpret_cast<jbyte*>(data.data()));
        if(env->ExceptionCheck())return JNI_FALSE;
        return e->sendFrame(uint32_t(id),uint32_t(flags),uint64_t(pts),enc,data.data(),data.size(),bitrate,fec,adaptiveSmooth)?JNI_TRUE:JNI_FALSE;
    }catch(...){return JNI_FALSE;}
}
extern "C" JNIEXPORT jboolean JNICALL Java_com_udprdp_common_NativeVideo_sendDirectNative(JNIEnv* env,jclass,jlong handle,jint id,jint flags,jlong pts,jint enc,jobject buffer,jint n,jint bitrate,jint fec,jboolean adaptiveSmooth,jint budgetUs,jlong deltaWindowUntilNs){
    auto* e=engine(handle);if(!e||!buffer||n<=0||size_t(n)>MAX_FRAME)return JNI_FALSE;
    const auto* data=static_cast<const uint8_t*>(env->GetDirectBufferAddress(buffer));
    if(!data||env->GetDirectBufferCapacity(buffer)<n)return JNI_FALSE;
    // The Kotlin lease stays alive throughout this synchronous JNI call.
    try{return e->sendFrame(uint32_t(id),uint32_t(flags),uint64_t(pts),enc,data,size_t(n),bitrate,fec,adaptiveSmooth,budgetUs,deltaWindowUntilNs)?JNI_TRUE:JNI_FALSE;}
    catch(...){return JNI_FALSE;}
}
extern "C" JNIEXPORT jbyteArray JNICALL Java_com_udprdp_common_NativeVideo_receiveNative(JNIEnv* env,jclass,jlong handle,jlongArray meta){
    auto* e=engine(handle);if(!e)return nullptr;
    try{
        auto f=e->tcp?e->receiveTcp():e->receiveUdp();if(!f)return nullptr;
        if(!meta||env->GetArrayLength(meta)<4)return nullptr;
        const jlong h[4]={jlong(f->id),jlong(f->flags),jlong(f->pts),jlong(f->enc)};
        jbyteArray out=env->NewByteArray(jsize(f->data.size()));if(!out)return nullptr;
        env->SetLongArrayRegion(meta,0,4,h);
        env->SetByteArrayRegion(out,0,jsize(f->data.size()),reinterpret_cast<jbyte*>(f->data.data()));
        e->recycleFrame(std::move(f));return out;
    }catch(...){e->pending.clear();e->haveExpected=false;e->losses++;if(e->tcp)e->resetClient(false);return nullptr;}
}
extern "C" JNIEXPORT jint JNICALL Java_com_udprdp_common_NativeVideo_stageReceiveNative(JNIEnv* env,jclass,jlong handle,jlongArray meta){
    auto* e=engine(handle);if(!e||!meta||env->GetArrayLength(meta)<4)return 0;
    try{
        // Never silently abandon a staged reference picture.
        if(e->stagedRx){e->stagedRx.reset();e->losses++;}
        e->tailWaitMs=0;
        e->stagedRx=e->tcp?e->receiveTcp():e->receiveUdp();
        // The loss can be reported with no AU. Kotlin clears this slot before each call.
        if(e->tailWaitMs>0&&e->losses==1&&env->GetArrayLength(meta)>=6){
            const jlong waited=e->tailWaitMs;
            env->SetLongArrayRegion(meta,5,1,&waited);
        }
        if(!e->stagedRx)return 0;
        const auto& f=*e->stagedRx;
        const jlong age=f.firstPacket==Clock::time_point{}?0:std::max<int64_t>(0,std::chrono::duration_cast<std::chrono::microseconds>(Clock::now()-f.firstPacket).count());
        const jlong h[5]={jlong(f.id),jlong(f.flags),jlong(f.pts),jlong(f.enc),age};
        env->SetLongArrayRegion(meta,0,std::min<jsize>(5,env->GetArrayLength(meta)),h);
        return jint(f.data.size());
    }catch(...){e->stagedRx.reset();e->pending.clear();e->haveExpected=false;e->losses++;if(e->tcp)e->resetClient(false);return 0;}
}
extern "C" JNIEXPORT jboolean JNICALL Java_com_udprdp_common_NativeVideo_copyReceiveNative(JNIEnv* env,jclass,jlong handle,jobject buffer,jint n){
    auto* e=engine(handle);if(!e||!e->stagedRx)return JNI_FALSE;
    auto f=std::move(e->stagedRx);
    auto* dst=buffer?static_cast<uint8_t*>(env->GetDirectBufferAddress(buffer)):nullptr;
    if(!dst||n<=0||size_t(n)!=f->data.size()||env->GetDirectBufferCapacity(buffer)<n){e->losses++;return JNI_FALSE;}
    memcpy(dst,f->data.data(),f->data.size());e->recycleFrame(std::move(f));return JNI_TRUE;
}
// Fast feedback is consumed separately before accepting the next AU.
// Full diagnostic counters stay accumulated in native until the 1s snapshot.
extern "C" JNIEXPORT jlong JNICALL Java_com_udprdp_common_NativeVideo_feedbackNative(JNIEnv*,jclass,jlong handle){
    auto* e=engine(handle);if(!e)return 0;
    const uint64_t loss=uint64_t(std::min<int64_t>(e->losses,0x7fffffffu));
    const uint64_t repair=uint64_t(std::min<int64_t>(e->repaired,0xffffffffu));
    e->losses=0;e->repaired=0;
    return jlong((loss<<32)|repair);
}
extern "C" JNIEXPORT void JNICALL Java_com_udprdp_common_NativeVideo_statsNative(JNIEnv* env,jclass,jlong handle,jlongArray out,jboolean diagnostics){
    if(!out||env->GetArrayLength(out)<40)return;
    auto* e=engine(handle);jlong s[45]{};s[44]=-1;
    if(e){
        s[0]=e->losses;s[1]=e->repaired;s[2]=e->packets;s[3]=e->invalid;
        s[4]=e->partialExpired;s[5]=e->missingSkipped;s[6]=e->windowSkipped;s[7]=e->crcFailed;
        e->losses=e->repaired=e->packets=e->invalid=0;
        e->partialExpired=e->missingSkipped=e->windowSkipped=e->crcFailed=0;
        s[8]=e->overflowSupported?e->socketDrops:-1;
        s[9]=e->receiveBuffer;
        s[10]=e->fullRxBatches;
        e->socketDrops=e->fullRxBatches=0;
        s[11]=e->rawGapUs;s[12]=e->kernelGapUs;s[13]=e->kernelLagUs;
        s[14]=e->seqHoles;s[15]=e->seqBack;s[16]=e->lateSkippedPackets;s[17]=e->lateSkippedFrames;
        s[18]=e->pendingMax;s[19]=e->assemblyMaxUs;s[20]=e->missingShards;s[21]=e->maxSkip;
        s[22]=e->firstSkip;s[23]=e->lastSkip;s[24]=e->firstDelivered;s[25]=e->lastDelivered;s[26]=e->rxBytes;
        e->rawGapUs=e->kernelGapUs=e->kernelLagUs=e->assemblyMaxUs=-1;
        e->seqHoles=e->seqBack=e->lateSkippedPackets=e->lateSkippedFrames=e->pendingMax=e->missingShards=e->maxSkip=e->rxBytes=0;
        e->firstSkip=e->lastSkip=e->firstDelivered=e->lastDelivered=-1;
        s[27]=e->txDatagrams;s[28]=e->txCalls;s[29]=e->txPartial;s[30]=e->txBlocked;
        s[31]=e->txMaxGapUs;s[32]=e->txMaxPaceUs;s[33]=e->txTrafficClass;
        s[34]=e->txSmoothFrames;s[35]=e->txFastFrames;s[36]=e->txPacingRateMbps;s[37]=e->txBatchSize;
        // TCP TX reuses sender-only UDP slots for the last failure snapshot.
        // Missing kernel data is -1; UDP TX and all RX slots are unchanged.
        if(e->tcp&&!e->receiver){
            s[27]=e->tcpFailureStage;s[28]=e->tcpFailureErrno;
            s[29]=e->tcpBytesRemaining;s[30]=e->tcpWouldBlock;s[31]=e->tcpLastPoll;
            s[32]=e->tcpOutq;s[33]=e->tcpNotSent;s[34]=e->tcpUnacked;
            s[35]=e->tcpProbes;s[36]=e->tcpRetransmits;s[37]=e->tcpRtoUs;
        }
        e->txSmoothFrames=e->txFastFrames=0;
        e->txDatagrams=e->txCalls=e->txPartial=e->txBlocked=e->txMaxPaceUs=0;e->txMaxGapUs=-1;
        s[38]=e->fastRecovery;s[39]=e->dependencyDiscard;
        e->fastRecovery=e->dependencyDiscard=0;
        s[40]=e->txNormalDeltaFrames;s[41]=e->txLargeDeltaFrames;
        s[42]=e->txNormalDeltaMaxMbps;s[43]=e->txLargeDeltaMaxMbps;
        e->txNormalDeltaFrames=e->txLargeDeltaFrames=e->txNormalDeltaMaxMbps=e->txLargeDeltaMaxMbps=0;
    }
    // Sample only the reporting UDP TX owner, never the packet hot path.
    if(diagnostics&&e&&!e->tcp&&!e->receiver&&e->fd>=0&&env->GetArrayLength(out)>=45){
        int queued=0;if(ioctl(e->fd,SIOCOUTQ,&queued)==0&&queued>=0)s[44]=queued;
    }
    env->SetLongArrayRegion(out,0,std::min<jsize>(45,env->GetArrayLength(out)),s);
}
extern "C" JNIEXPORT void JNICALL Java_com_udprdp_common_NativeVideo_cancelNative(JNIEnv*,jclass,jlong handle){if(auto* e=engine(handle))e->cancelled.store(true,std::memory_order_relaxed);}
extern "C" JNIEXPORT void JNICALL Java_com_udprdp_common_NativeVideo_closeNative(JNIEnv*,jclass,jlong handle){delete engine(handle);}
