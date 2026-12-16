#include "../../main/cpp/diagnostic_impairment.hpp"
#include <cassert>
int main(){
    using namespace diag_impairment;
    int count=0;for(int seq=0;seq<1000;seq++)count+=drop(1,seq,1,false,0);
    assert(count==10&&!drop(1,100,1,false,1)&&!drop(0,100,90,false,0));
    assert(drop(2,1,90,false,0)&&drop(2,1,270,false,3)&&!drop(2,1,90,true,0)&&!drop(2,1,91,false,0));
    assert(exactLocalSeries(42,100,110,9,42,100,101,110));
    assert(!exactLocalSeries(42,100,110,9,43,100,101,110));
    assert(!exactLocalSeries(42,100,110,9,42,99,101,110));
    assert(!exactLocalSeries(42,100,110,9,42,100,102,110));
    assert(!exactLocalSeries(42,100,110,9,42,100,101,109));
    assert(!exactLocalSeries(42,100,111,10,42,100,101,111));
    assert(reorder(3,16,2)&&!reorder(3,16,1)&&!reorder(3,17,2)&&stall(4,32)&&!stall(0,32));
}
