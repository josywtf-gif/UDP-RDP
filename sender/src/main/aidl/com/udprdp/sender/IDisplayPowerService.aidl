package com.udprdp.sender;

interface IDisplayPowerService {
    boolean setScreenOff(IBinder owner, boolean off) = 0;
    String prepareConsole(IBinder owner, int shortEdge) = 1;
    boolean restoreConsole(IBinder owner) = 2;
    void destroy() = 16777114;
}
