package com.udprdp.sender;

interface IDisplayPowerService {
    boolean setScreenOff(IBinder owner, boolean off) = 0;
    void destroy() = 16777114;
}
