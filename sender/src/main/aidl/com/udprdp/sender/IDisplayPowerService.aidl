package com.udprdp.sender;

interface IDisplayPowerService {
    String prepareDisplay(IBinder owner, int shortEdge, boolean limitRefresh, out int[] appliedProfile) = 1;
    boolean restoreDisplay(IBinder owner) = 2;
    void destroy() = 16777114;
}
