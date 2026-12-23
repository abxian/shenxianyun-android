#!/usr/bin/env python3
"""Static integration guards plus executable pure Kotlin policy regression.
Python3, Java, kotlinc required for --kotlin; no Android/user config/network IO.
"""
import pathlib,subprocess,tempfile,sys
r=pathlib.Path(__file__).resolve().parents[1]
s=(r/'app/src/main/java/com/github/kr328/clash/MainActivity.kt').read_text()
network=(r/'app/src/main/java/com/github/kr328/clash/ManagedProfile.kt').read_text()
layout=(r/'design/src/main/res/layout/design_main.xml').read_text()
assert '(clashRunning || activityStarted)' in s
assert 'KEY_SUBSCRIPTION_REVISION' in s and 'KEY_ACCESS_RESTRICTION' in s
assert s.index('val updateState = knownState ?: queryUpdateState(code)') < s.index('val content = withTimeout(20_000) { fetchManagedSubscription(credentials) }')
assert s.index('val updateState = knownState ?: queryUpdateState(code)') < s.index('val ticket = issueManagedImportTicket(code, apiBase)')
assert 'error !is ManagedSubscriptionUnauthorized' not in s, 'Do not silently reauthorize revoked credentials'
assert 'readManagedUpdateState(code, stableClientId())' in s
assert '(status == 403 || status == 404) && isConfirmedSubscriptionRestriction(reason)' in s
# State checks now delegate to the shared management transport. Follow that
# wiring: merely keeping the old function-name-local text check rejects the
# safe refactor, while deleting the check could hide VPN-dependent requests.
transport=(r/'service/src/main/java/com/github/kr328/clash/service/traffic/RelayTransport.kt').read_text()
state=network[network.index('internal suspend fun Context.readManagedUpdateState'):]
compact=lambda text: ''.join(text.split())
assert 'RelayTransport.entry(' in state and '"state"' in state, 'State must use shared management transport'
request=transport[transport.index('fun request('):transport.index('private fun grant(')]
assert 'hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)' in compact(request)
assert 'hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)' in compact(request), 'Underlying routes must exclude VPN networks'
assert 'for(networkinunderlying+listOf(null))' in compact(request), 'Underlying network must be attempted before default routing'
assert 'network?.openConnection(target)' in compact(request), 'Selected underlying network must own the socket'
assert 'instanceFollowRedirects=false' in compact(request), 'Do not forward managed credentials through redirects'
entry=transport[transport.index('fun entry('):transport.index('fun enqueue(')]
assert '"state"->"/api/v2/client/state"' in compact(entry)
assert 'request(context,base.trimEnd' in compact(entry) and '/v1/client/$TENANT/$operation' in entry
assert 'reply.status<500&&!gatewayDenial' in compact(entry), 'Business auth failures must not replay through fallback'
resolver=(r/'app/src/main/java/com/github/kr328/clash/EndpointResolver.kt').read_text()
assert 'https://sxy-api.52nm.de:5443' in resolver
assert 'https://sxy.52nm.de:5443/endpoints.json' in resolver
assert 'listOf(DEFAULT_API_BASE, ALTERNATE_API_BASE)' in resolver
assert '(listOf(apiBase)+stateAlternates).distinct()' in compact(entry)
assert entry.index('for (base in routes)') < entry.index('/v1/client/$TENANT/$operation')
assert 'operation == "state"' in entry
assert 'stateAlternates = EndpointResolver.managedStateAlternates(apiBase)' in state
assert 'reply.apiBase?.let(EndpointResolver::setActive)' in state
download=network[network.index('internal suspend fun Context.fetchManagedSubscription'):network.index('internal suspend fun Context.installManagedProfile')]
assert 'managedSubscriptionApiBase(savedBase)' in download
assert download.index('if (switched) downloadFromDeviceApi(activeBase)') < download.index('URL(credentials.subscriptionUrl)')
assert download.index('if (!switched) downloadFromDeviceApi(activeBase)') < download.index('RelayTransport.subscription(')
assert 'credentials.deviceToken' in download and 'throw ManagedSubscriptionUnauthorized()' in download
assert 'withTimeout(10_000) { queryUpdateState(code) }' not in s
assert 'url in AUTHORITATIVE_DISCOVERY_URLS' in resolver
rotation=resolver[resolver.index('suspend fun rotate()'):]
assert rotation.index('pickApiBase(tried)') < rotation.index('refresh()') < rotation.index('it in tried')
assert '(discoveredManagedBases() + ALTERNATE_API_BASE + DEFAULT_API_BASE + RECOVERY_API_BASE)' in resolver
assert 'DEFAULT_API_BASE = "https://sxy-api.010199.xyz:5443"' in resolver
assert 'savedBase in PINNED_API_BASES + RECOVERY_API_BASE + LEGACY_EDGE_API_BASE' in resolver
assert 'it == DEFAULT_API_BASE || it == RECOVERY_API_BASE' in resolver
assert resolver.index('domains.010199.xyz') < resolver.index('domains.52nm.de')
assert 'EndpointResolver.trafficApiBase(credentials.apiBase)' in s
assert 'https://sxy.010199.xyz:5443/sxy/$filename' in resolver
assert 'DOMAIN-SUFFIX,010199.xyz,DIRECT' in s
assert 'renewalNeeded' in layout and 'Request.RenewCode' in layout
assert 'activationCode == null || activationExpiresAt == null ? View.GONE : View.VISIBLE' in layout
assert '!clashRunning || activationExpiresAt == null' not in layout
assert '@string/activation_expiry_pending' not in layout
design=(r/'design/src/main/java/com/github/kr328/clash/design/MainDesign.kt').read_text()
assert 'binding.activationExpiresAt = expiresAt?.trim()?.takeIf' in design
assert 'it.isNotEmpty() && !it.equals("null", ignoreCase = true)' in design
assert 'lastSubscriptionUpdateCheck = 0L' in s
assert 'recoverFromExpired' not in s, 'Old token-rotating recovery must be removed'
assert s.index('if (code.isNotBlank() && onCodeTrack)') < s.index('requestSubscriptionRefresh(force = !validCachedProfile)',s.index('if (code.isNotBlank() && onCodeTrack)')) < s.index('val vpnRequest = startClashService()')
print('PASS: Android integration guards (stopped checks, foreground wake, pre-download revision, original credential, rejection classification, underlying network, renewal entry, startup authority)')
if '--kotlin' in sys.argv:
    with tempfile.TemporaryDirectory(prefix='sxy-recovery-policy-') as tmp:
        p=pathlib.Path(tmp); (p/'Check.kt').write_text('''package com.github.kr328.clash
fun main() {
    fun checkPolicy(expected: Boolean, startup: Boolean=false, restricted: Boolean=false, expiry: Boolean=false, local: Long=100, remote: Long=100, before: String?="old", after: String?="old") {
        check(shouldRefreshAccessSubscription(startup,restricted,expiry,local,remote,before,after)==expected)
    }
    checkPolicy(true,startup=true)
    checkPolicy(true,restricted=true)
    checkPolicy(true,expiry=true)
    checkPolicy(true,remote=10,after="moved")
    checkPolicy(true,remote=101,after=null)
    checkPolicy(false)
    checkPolicy(false,remote=10,after=null)
    checkPolicy(true,before=null,after="first")
    println("PASS: 8 executable production Kotlin recovery decisions")
}
''')
        subprocess.run(['kotlinc',str(r/'app/src/main/java/com/github/kr328/clash/AccessRecoveryPolicy.kt'),str(p/'Check.kt'),'-include-runtime','-d',str(p/'check.jar')],check=True)
        subprocess.run(['java','-jar',str(p/'check.jar')],check=True)
