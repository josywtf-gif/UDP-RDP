package com.udprdp.common

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.wifi.WpsInfo
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pGroup
import android.net.wifi.p2p.WifiP2pManager
import android.net.wifi.p2p.nsd.WifiP2pDnsSdServiceInfo
import android.net.wifi.p2p.nsd.WifiP2pDnsSdServiceRequest
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.UUID

/** Main-thread owner of connection setup only. No discovery, scans or new
 * transport workers during playback. A group belongs to UDP-RDP, not Miracast. */
@SuppressLint("MissingPermission")
class WifiDirectLink private constructor(context:Context,private val receiver:Boolean) {
    companion object {
        private const val INSTANCE="UDP-RDP"
        private const val TYPE="_udprdp._udp"
        private const val TAG="UDP-RDP-Direct"
        private const val GROUP_SUFFIX="-UDPRDP"
        private var sender:WifiDirectLink?=null
        fun sender(context:Context):WifiDirectLink=sender ?: WifiDirectLink(context,false).also { sender=it }
        fun receiver(context:Context)=WifiDirectLink(context,true)
        fun supported(context:Context)=context.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT)
        private fun permission()=if(Build.VERSION.SDK_INT>=33)Manifest.permission.NEARBY_WIFI_DEVICES else Manifest.permission.ACCESS_FINE_LOCATION
        fun permissions()=if(Build.VERSION.SDK_INT>=33)arrayOf(permission())
            else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION,Manifest.permission.ACCESS_COARSE_LOCATION)
        fun permitted(context:Context)=context.checkSelfPermission(permission())==PackageManager.PERMISSION_GRANTED
        fun locationEnabled(context:Context)=context.getSystemService(LocationManager::class.java)?.isLocationEnabled==true
        fun releaseSender(address:String?) {
            val link=sender ?: return
            // A stale service cleanup must not remove a later connection.
            if(address!=null && link.peerAddress==address && link.inStream)link.release()
        }
        fun isFiveGhz(frequency:Int)=frequency in 4900..5895
        internal fun overlappingSubnets(a:ByteArray,aBits:Int,b:ByteArray,bBits:Int):Boolean =
            aBits in 1..32 && bBits in 1..32 && sameSubnet(a,b,minOf(aBits,bBits))
        internal fun sameSubnet(a:ByteArray,b:ByteArray,bits:Int):Boolean {
            if(a.size!=4 || b.size!=4 || bits !in 1..32)return false
            for(i in 0 until bits)
                if(((a[i/8].toInt() xor b[i/8].toInt()) and (128 shr (i%8)))!=0)return false
            return true
        }
    }
    private val app=context.applicationContext
    private val ownership=app.getSharedPreferences("udprdp_p2p_owner",Context.MODE_PRIVATE)
    private val ownedKey="sender_group"
    private val manager=app.getSystemService(WifiP2pManager::class.java)
    private val main=Handler(Looper.getMainLooper())
    private var channel:WifiP2pManager.Channel?=null
    private var registered=false
    private var channelSerial=0
    private var epoch=0
    private var wanted=false
    private var busy=false
    private var advertising=false
    private var browsing=false
    private var scanAt=0L
    private var groupName:String?=null
    private var connecting=false
    private var invited=false
    private var inviteAttempts=0
    private var nextInviteAt=0L
    private var inviteScanPending=false
    private var inviteScanSerial=0
    private var peerRefreshes=0
    private var releasing=false
    private var deadline=0L
    private var peer:Tv?=null
    private var result:((String?,String?)->Unit)?=null
    private var streamLost:(()->Unit)?=null
    private var found:((Tv)->Unit)?=null
    private var receiverChanged:(()->Unit)?=null
    private var receiverReady:()->Boolean={false}
    private var handshake:Discovery?=null
    @Volatile private var routeBinding:P2pRoute?=null
    @Volatile var peerAddress:String?=null;private set
    @Volatile var frequency=0;private set
    var inStream=false;private set
    val reserved:Boolean get()=groupName!=null || connecting || releasing
    val pending:Boolean get()=connecting || releasing
    private val serviceId=UUID.randomUUID().toString()
    private val events=object:BroadcastReceiver() {
        override fun onReceive(context:Context,intent:Intent) {
            when(intent.action) {
                WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> inspect()
                WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION -> {
                    if(intent.getIntExtra(WifiP2pManager.EXTRA_WIFI_STATE,0)==WifiP2pManager.WIFI_P2P_STATE_ENABLED)tick()
                    else if(releasing) {
                        clearGroup();receiverChanged?.invoke()
                        if(wanted && !busy){scanAt=0;tick()}else closeChannel()
                    } else if(reserved)fail("Wi-Fi Direct отключён")
                }
            }
        }
    }
    private fun action(ok:()->Unit={},bad:(Int)->Unit={}):WifiP2pManager.ActionListener =
        object:WifiP2pManager.ActionListener {
            override fun onSuccess()=ok()
            override fun onFailure(reason:Int)=bad(reason)
        }
    private fun open():Boolean {
        if(channel!=null)return true
        if(!supported(app) || !permitted(app) || manager==null)return false
        return runCatching {
            val serial=++channelSerial
            val ch=manager.initialize(app,main.looper) {
                if(serial==channelSerial) {
                    channel=null;advertising=false;browsing=false
                    if(!releasing) {
                        if(reserved)fail("Соединение Wi-Fi Direct потеряно")
                        if(wanted)main.postDelayed({tick()},1000)
                    }
                }
            } ?: return false
            channel=ch
            if(!registered) {
                val filter=IntentFilter().apply {
                    addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
                    addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
                }
                if(Build.VERSION.SDK_INT>=33)app.registerReceiver(events,filter,Context.RECEIVER_EXPORTED)
                else @Suppress("DEPRECATION") app.registerReceiver(events,filter)
                registered=true
            }
            true
        }.onFailure { Log.w(TAG,"P2P initialization",it) }.getOrDefault(false)
    }
    private val timer=Runnable { tick() }
    private fun tick() {
        main.removeCallbacks(timer)
        if(!wanted && !reserved)return
        if(!open()) {
            if(wanted)main.postDelayed(timer,3000)
            return
        }
        val now=SystemClock.elapsedRealtime()
        if(connecting && now>=deadline){fail("Не удалось установить Wi-Fi Direct 5 ГГц");return}
        if(reserved && !busy && !inStream && !connecting && !releasing && now>=deadline){release();return}
        if(reserved && !inStream && !busy)inspect()
        if(!reserved && !busy && wanted && now>=scanAt) {
            scanAt=now+12_000
            if(receiver)advertise() else if(locationEnabled(app))browse()
        }
        if(!inStream && (!busy || reserved))main.postDelayed(timer,if(reserved)500 else 3000)
    }
    fun listenReceiver(ready:()->Boolean,changed:()->Unit) {
        check(receiver)
        receiverReady=ready;receiverChanged=changed;wanted=true;busy=false;scanAt=0
        if(open())inspect()
        tick()
    }
    fun browseSender(callback:(Tv)->Unit) {
        check(!receiver)
        found=callback;wanted=true
        if(!reserved && !busy && !browsing){scanAt=0;tick()}
    }
    fun stopBrowsing() {
        found=null;wanted=false
        if(!reserved) { stopDiscovery();closeChannel() }
    }
    private fun advertise() {
        val ch=channel ?: return
        val m=manager ?: return
        if(!advertising) {
            advertising=true
            val gen=epoch
            val service=WifiP2pDnsSdServiceInfo.newInstance(INSTANCE,TYPE,mapOf("id" to serviceId,"model" to Build.MODEL.take(80)))
            runCatching { m.addLocalService(ch,service,action({
                if(gen==epoch && wanted && !busy && !reserved && locationEnabled(app))runCatching { m.discoverPeers(ch,action()) }
            },{
                if(gen==epoch){advertising=false;Log.w(TAG,"Local service failed: $it")}
            })) }.onFailure { advertising=false }
        } else if(locationEnabled(app))runCatching { m.discoverPeers(ch,action()) }
    }
    private fun browse() {
        val ch=channel ?: return
        val m=manager ?: return
        if(browsing){runCatching { m.discoverServices(ch,action()) };return}
        val gen=epoch
        browsing=true
        runCatching {
            m.setDnsSdResponseListeners(ch,{_,_,_-> },{domain,record,device->
                if(gen==epoch && wanted && !reserved && !busy &&
                    domain.trimEnd('.').equals("$INSTANCE.$TYPE.local",true)) {
                    val id=record["id"].orEmpty()
                    val mac=device.deviceAddress.orEmpty()
                    if(id.isNotBlank() && mac.matches(Regex("(?i)[0-9a-f]{2}(:[0-9a-f]{2}){5}"))) {
                        val model=record["model"].orEmpty().ifBlank { device.deviceName.orEmpty() }
                        found?.invoke(Tv("UDP-RDP $model",model,"p2p:$mac",id))
                    }
                }
            })
            m.addServiceRequest(ch,WifiP2pDnsSdServiceRequest.newInstance(INSTANCE,TYPE),action({
                if(gen==epoch && wanted && !reserved)runCatching { m.discoverServices(ch,action()) }
            },{
                if(gen==epoch){browsing=false;Log.w(TAG,"Service request failed: $it")}
            }))
        }.onFailure { browsing=false }
    }
    private fun stopDiscovery() {
        val ch=channel ?: return
        val m=manager ?: return
        epoch++;advertising=false;browsing=false
        runCatching { m.stopPeerDiscovery(ch,action()) }
        if(receiver)runCatching { m.clearLocalServices(ch,action()) }
        else runCatching { m.clearServiceRequests(ch,action()) }
        main.removeCallbacks(timer)
    }
    fun connect(tv:Tv,complete:(String?,String?)->Unit) {
        check(!receiver)
        if(reserved || !tv.ip.startsWith("p2p:") || tv.directId.isBlank() || !open()){
            complete(null,"Wi-Fi Direct недоступен");return
        }
        val ch=channel ?: return
        val m=manager ?: return
        val gen=++epoch
        connecting=true;peer=tv;result=complete;deadline=SystemClock.elapsedRealtime()+45_000
        // Recover a recorded group left by a previous process, or an empty
        // locally-owned legacy UDP-RDP group. Never remove an active foreign group.
        fun prepareGroup() {
            if(gen!=epoch || !connecting || channel!==ch)return
            runCatching { m.requestGroupInfo(ch) { existing ->
                if(gen!=epoch || !connecting || channel!==ch)return@requestGroupInfo
                if(existing!=null) {
                    val name=existing.networkName.orEmpty()
                    val ours=existing.isGroupOwner && (name==ownership.getString(ownedKey,null) ||
                        (existing.clientList.isEmpty() && name.matches(Regex("DIRECT-[0-9a-f]{2}-UDPRDP"))))
                    if(!ours){fail("Активна чужая группа Wi-Fi Direct / Miracast: "+name);return@requestGroupInfo}
                    Log.i(TAG,"Recovering previous UDP-RDP group: "+name)
                    runCatching { m.removeGroup(ch,action({}, { Log.w(TAG,"Group removal pending: "+it) })) }
                    main.postDelayed({prepareGroup()},1000)
                    return@requestGroupInfo
                }
                stopDiscovery()
                val attempt=epoch
                val suffix=UUID.randomUUID().toString().replace("-","")
                val name="DIRECT-"+suffix.take(2)+"-"+suffix.substring(2,10)+GROUP_SUFFIX
                groupName=name
                ownership.edit().putString(ownedKey,name).apply()
                val config=WifiP2pConfig.Builder().setNetworkName(name).setPassphrase(suffix.take(20))
                    .setGroupOperatingBand(WifiP2pConfig.GROUP_OWNER_BAND_5GHZ).enablePersistentMode(false).build()
                runCatching { m.createGroup(ch,config,action({
                    if(epoch==attempt && connecting)inspect()
                },{
                    if(epoch==attempt && connecting)fail("Не удалось создать группу Wi-Fi Direct 5 ГГц ($it): системный отказ создания группы")
                })) }.onFailure { fail("Создание Wi-Fi Direct не поддерживается") }
                tick()
            } }.onFailure { fail("Не удалось проверить Wi-Fi Direct") }
        }
        prepareGroup()
        tick()
    }
    private fun route(group:WifiP2pGroup):Inet4Address? = runCatching {
        NetworkInterface.getByName(group.getInterface())?.inetAddresses?.toList()
            ?.filterIsInstance<Inet4Address>()?.firstOrNull { !it.isLoopbackAddress && !it.isLinkLocalAddress }
    }.getOrNull()
    private fun inspect() {
        val ch=channel ?: return
        val m=manager ?: return
        if(releasing)return
        val gen=epoch
        runCatching { m.requestGroupInfo(ch) { group ->
            if(gen!=epoch || releasing)return@requestGroupInfo
            if(group==null) {
                if(inStream || (receiver && groupName!=null) || (!receiver && invited))lost()
                return@requestGroupInfo
            }
            val name=group.networkName.orEmpty()
            if(receiver) {
                if(!wanted || (busy && groupName==null) || group.isGroupOwner || !name.endsWith(GROUP_SUFFIX))return@requestGroupInfo
                if(groupName==null) {
                    groupName=name;deadline=SystemClock.elapsedRealtime()+60_000
                    stopDiscovery();receiverChanged?.invoke();tick()
                    return@requestGroupInfo
                }
                if(groupName!=name)return@requestGroupInfo
            } else if(groupName!=name)return@requestGroupInfo
            if(!isFiveGhz(group.frequency)){
                if(receiver && busy)lost() else fail("Wi-Fi Direct: группа не на 5 ГГц")
                return@requestGroupInfo
            }
            frequency=group.frequency
            val address=route(group) ?: return@requestGroupInfo
            val iface=group.getInterface()
            val binding=routeBinding?.takeIf { it.local==address && it.interfaceName==iface } ?: P2pRoute(address,iface).also { routeBinding=it }
            if(!binding.valid()) { fail("Wi-Fi Direct: конфликт подсетей или P2P недоступен");return@requestGroupInfo }
            if(!receiver) {
                if(!group.isGroupOwner){fail("Wi-Fi Direct: неверная роль группы");return@requestGroupInfo}
                if(connecting && !invited && SystemClock.elapsedRealtime()>=nextInviteAt) {
                    val selected=peer ?: return@requestGroupInfo
                    if(inviteScanPending)return@requestGroupInfo
                    inviteScanPending=true
                    val scan=++inviteScanSerial
                    peerRefreshes++
                    nextInviteAt=SystemClock.elapsedRealtime()+2000L
                    // Creating an autonomous group can invalidate supplicant's peer cache.
                    // Discover again on the formed group before attempting an invitation.
                    if(handshake==null)handshake=Discovery(app,false){tv->main.post { acceptBeacon(tv) }}.also { it.start(lan=false,directRoute=binding) }
                    val mac=selected.ip.removePrefix("p2p:")
                    runCatching { m.discoverPeers(ch,action({},{
                        Log.d(TAG,"Peer refresh before invite: $it")
                    })) }
                    main.postDelayed({
                        if(gen==epoch && scan==inviteScanSerial && connecting && !invited && channel===ch) {
                            runCatching { m.requestPeers(ch) { peers ->
                                if(gen!=epoch || scan!=inviteScanSerial || !connecting || invited || channel!==ch)return@requestPeers
                                inviteScanPending=false
                                if(peers.deviceList.none { it.deviceAddress.equals(mac,true) } && peerRefreshes<3) {
                                    Log.d(TAG,"Selected TV not yet present in P2P peer cache")
                                    return@requestPeers
                                }
                                // Some TV stacks omit an already-discovered peer from a
                                // refreshed list. Try the DNS-SD address after bounded refreshes.
                                invited=true;inviteAttempts++
                                val config=WifiP2pConfig().apply { deviceAddress=mac;groupOwnerIntent=15;wps.setup=WpsInfo.PBC }
                                runCatching { m.connect(ch,config,action({},{
                                    if(connecting && gen==epoch) {
                                        if((it==WifiP2pManager.ERROR || it==WifiP2pManager.BUSY) && inviteAttempts<3) {
                                            invited=false;nextInviteAt=SystemClock.elapsedRealtime()+2000L
                                            Log.w(TAG,"P2P invite retry $inviteAttempts: $it")
                                        } else fail("Wi-Fi Direct: системное приглашение не отправлено ($it)")
                                    }
                                })) }.onFailure { fail("Ошибка приглашения Wi-Fi Direct") }
                            } }.onFailure { inviteScanPending=false }
                            // Do not wait forever for a vendor requestPeers callback.
                            main.postDelayed({if(gen==epoch && scan==inviteScanSerial && connecting)inviteScanPending=false},1500)
                        }
                    },750)
                }
            } else if(!busy && handshake==null) {
                m.requestConnectionInfo(ch) { info ->
                    if(gen!=epoch || busy || handshake!=null || !info.groupFormed || info.isGroupOwner || groupName!=name)return@requestConnectionInfo
                    val owner=info.groupOwnerAddress?.hostAddress ?: return@requestConnectionInfo
                    if(!validRoute(owner)){fail("Wi-Fi Direct: конфликт маршрутов");return@requestConnectionInfo}
                    peerAddress=owner
                    handshake=Discovery(app,true).also {
                        it.quietWhen={ !receiverReady() }
                        it.start(lan=false,directTarget=info.groupOwnerAddress,directId=serviceId,directRoute=binding)
                    }
                    receiverChanged?.invoke()
                }
            }
        } }.onFailure { Log.w(TAG,"Group inspection",it) }
    }
    fun routeFor(address:String?):P2pRoute? = routeBinding?.takeIf { !releasing && address!=null && peerAddress==address && validRoute(address) }
    fun validRoute(address:String):Boolean = runCatching {
        routeBinding?.valid(InetAddress.getByName(address))==true
    }.getOrDefault(false)
    private fun acceptBeacon(tv:Tv) {
        if(!connecting || tv.directId!=peer?.directId || !validRoute(tv.ip))return
        connecting=false;peerAddress=tv.ip
        handshake?.stop();handshake=null
        val callback=result;result=null;found=null
        // The user still needs to grant MediaProjection consent.
        deadline=SystemClock.elapsedRealtime()+60_000
        main.removeCallbacks(timer);main.postDelayed(timer,500)
        callback?.invoke(tv.ip,null)
    }
    fun takeSender(address:String,onLost:()->Unit):Boolean {
        if(receiver || peerAddress!=address || !isFiveGhz(frequency) || !validRoute(address))return false
        inStream=true;wanted=false;found=null;streamLost=onLost;main.removeCallbacks(timer)
        return true
    }
    fun receiverBusy(active:Boolean) {
        check(receiver)
        busy=active
        // A LAN/USB session can start while an old P2P group is draining.
        // Never invalidate that asynchronous cleanup epoch.
        if(releasing)return
        if(active) {
            stopDiscovery();handshake?.stop();handshake=null
        } else {
            if(reserved)release() else {scanAt=0;tick()}
        }
    }
    fun closeReceiver() {
        wanted=false;receiverChanged=null;receiverReady={false};busy=false
        release()
    }
    fun cancelSender() {
        if(!receiver && !inStream)release()
    }
    private fun lost() {
        if(receiver) {
            handshake?.stop();handshake=null
            clearGroup();receiverChanged?.invoke()
            if(!busy && wanted){scanAt=0;tick()}
        } else if(inStream) {
            // Do not let an overlapping router route replace the P2P session.
            frequency=0;routeBinding=null
            val callback=streamLost;streamLost=null;callback?.invoke()
        } else fail("Wi-Fi Direct потерян")
    }
    private fun fail(message:String) {
        Log.w(TAG,message)
        if(inStream) { lost();return }
        val callback=result;result=null
        release()
        callback?.invoke(null,message)
    }
    private fun clearGroup() {
        if(!receiver && groupName!=null && groupName==ownership.getString(ownedKey,null))ownership.edit().remove(ownedKey).apply()
        groupName=null;connecting=false;invited=false;inviteAttempts=0;nextInviteAt=0L;inviteScanPending=false;inviteScanSerial++;peerRefreshes=0;releasing=false;inStream=false
        peerAddress=null;peer=null;routeBinding=null;frequency=0;streamLost=null
    }
    private fun release() {
        if(releasing)return
        val owned=groupName
        stopDiscovery();handshake?.stop();handshake=null
        result=null;found=null
        if(!receiver)wanted=false
        if(owned==null || manager==null) {
            clearGroup();receiverChanged?.invoke()
            if(wanted && !busy){scanAt=0;tick()}else closeChannel()
            return
        }
        releasing=true
        val gen=epoch
        fun done() {
            if(gen!=epoch || !releasing)return
            clearGroup();receiverChanged?.invoke()
            if(wanted && !busy){scanAt=0;tick()}else closeChannel()
        }
        // Only remove the exact app-owned group. Never tear down Miracast or
        // an unrelated P2P connection. Cancel a pending formation as well.
        // removeGroup success acknowledges the request, not the disconnection.
        // Wait for the framework to report that our exact group is gone.
        var attempts=0
        var handledAttempt=0
        var emptyChecks=0
        fun verify() {
            if(gen!=epoch || !releasing)return
            val attempt=++attempts
            if(attempt==13)Log.w(TAG,"Group teardown not yet confirmed: $owned; LAN and USB remain independent")
            val currentChannel=channel ?: if(open())channel else null
            if(currentChannel!=null)runCatching {
                manager.requestGroupInfo(currentChannel) { current ->
                    if(gen!=epoch || !releasing || attempt<=handledAttempt || channel!==currentChannel)return@requestGroupInfo
                    handledAttempt=attempt
                    if(current?.networkName==owned) {
                        emptyChecks=0
                        runCatching { manager.removeGroup(currentChannel,action()) }
                    } else if(current==null && !receiver && ++emptyChecks<2) {
                        runCatching { manager.cancelConnect(currentChannel,action()) }
                    } else done()
                }
            }
            // Even a missing framework callback must not re-enable discovery
            // while our group may still exist. Back off instead of forcing done.
            main.postDelayed({verify()},if(attempt<=12)500 else 2000)
        }
        verify()
    }
    private fun closeChannel() {
        main.removeCallbacks(timer)
        channelSerial++;runCatching { channel?.close() };channel=null
        if(registered){runCatching { app.unregisterReceiver(events) };registered=false}
    }
}
