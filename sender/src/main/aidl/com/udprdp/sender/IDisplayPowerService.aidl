package com.udprdp.sender;

interface IDisplayPowerService {
    boolean setDimmed(IBinder owner, boolean enabled) = 0;
    String prepareConsole(IBinder owner, int shortEdge, int user, String consolePackage) = 1;
    boolean restoreConsole(IBinder owner) = 2;
    void destroy() = 16777114;
}
