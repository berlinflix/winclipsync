package com.winclipsync;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import java.math.BigInteger;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.Principal;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.security.spec.ECGenParameterSpec;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.Set;
import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.X509ExtendedKeyManager;
import javax.security.auth.x500.X500Principal;

final class PeerIdentity {
    private static final String ALIAS = "winclipsync.peer.tls";

    private static synchronized KeyStore store() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (!store.containsAlias(ALIAS)) {
            KeyPairGenerator generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore");
            long now = System.currentTimeMillis();
            generator.initialize(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN | KeyProperties.PURPOSE_VERIFY)
                    .setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1"))
                    .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_NONE)
                    .setCertificateSubject(new X500Principal("CN=WinClipSync Android peer"))
                    .setCertificateSerialNumber(new BigInteger(128, new SecureRandom()).add(BigInteger.ONE))
                    .setCertificateNotBefore(new Date(now - 86400000L))
                    .setCertificateNotAfter(new Date(now + 5L * 365 * 86400000L)).build());
            generator.generateKeyPair();
        }
        ((X509Certificate) store.getCertificate(ALIAS)).checkValidity();
        return store;
    }

    static String pin() throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(store().getCertificate(ALIAS).getEncoded());
        StringBuilder hex = new StringBuilder(64);
        for (byte value : digest) { hex.append(Character.forDigit((value & 255) >>> 4, 16)); hex.append(Character.forDigit(value & 15, 16)); }
        return hex.toString();
    }

    static String id() throws Exception { return pin().substring(0, 32); }

    static SSLContext server() throws Exception {
        KeyStore keys = store();
        PrivateKey key = (PrivateKey) keys.getKey(ALIAS, null);
        X509Certificate certificate = (X509Certificate) keys.getCertificate(ALIAS);
        if (key == null || certificate == null) throw new java.security.KeyStoreException("Android peer key unavailable");
        KeyManager manager = new X509ExtendedKeyManager() {
            @Override public String[] getClientAliases(String type, Principal[] issuers) { return null; }
            @Override public String chooseClientAlias(String[] types, Principal[] issuers, Socket socket) { return null; }
            @Override public String[] getServerAliases(String type, Principal[] issuers) { return "EC".equals(type) ? new String[] { ALIAS } : null; }
            @Override public String chooseServerAlias(String type, Principal[] issuers, Socket socket) { return "EC".equals(type) ? ALIAS : null; }
            @Override public String chooseEngineServerAlias(String type, Principal[] issuers, SSLEngine engine) { return "EC".equals(type) ? ALIAS : null; }
            @Override public X509Certificate[] getCertificateChain(String alias) { return ALIAS.equals(alias) ? new X509Certificate[] { certificate } : null; }
            @Override public PrivateKey getPrivateKey(String alias) { return ALIAS.equals(alias) ? key : null; }
        };
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(new KeyManager[] { manager }, null, null);
        return context;
    }

    static Network wifi(Context context) {
        ConnectivityManager connectivity = context.getSystemService(ConnectivityManager.class);
        for (Network network : connectivity.getAllNetworks()) {
            NetworkCapabilities capabilities = connectivity.getNetworkCapabilities(network);
            if (capabilities != null && capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    && !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return network;
        }
        return null;
    }

    static Network wifi(Context context, InetAddress remote) {
        InterfaceAddress route = localRoute(context, remote);
        if (route == null) return null;
        ConnectivityManager connectivity = context.getSystemService(ConnectivityManager.class);
        for (Network network : connectivity.getAllNetworks()) {
            NetworkCapabilities capabilities = connectivity.getNetworkCapabilities(network);
            LinkProperties properties = connectivity.getLinkProperties(network);
            if (capabilities != null && capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    && !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) && properties != null
                    && properties.getLinkAddresses().stream().anyMatch(address -> address.getAddress().equals(route.getAddress()))) return network;
        }
        return null;
    }

    static String localHosts(Context context) {
        ArrayList<String> hosts = new ArrayList<>();
        try {
            Set<String> wifiNames = new HashSet<>();
            ConnectivityManager connectivity = context.getSystemService(ConnectivityManager.class);
            for (Network network : connectivity.getAllNetworks()) {
                NetworkCapabilities capabilities = connectivity.getNetworkCapabilities(network);
                LinkProperties properties = connectivity.getLinkProperties(network);
                if (capabilities != null && capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                        && !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) && properties != null)
                    wifiNames.add(properties.getInterfaceName());
            }
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces != null && interfaces.hasMoreElements()) {
                NetworkInterface adapter = interfaces.nextElement();
                String name = adapter.getName();
                if (!adapter.isUp() || adapter.isLoopback() || !(wifiNames.contains(name) || name.startsWith("wlan")
                        || name.startsWith("swlan") || name.startsWith("ap") || name.startsWith("wifi"))) continue;
                Enumeration<InetAddress> addresses = adapter.getInetAddresses();
                while (addresses.hasMoreElements()) {
                    InetAddress address = addresses.nextElement();
                    if (address instanceof Inet4Address && !address.isLoopbackAddress() && !address.isAnyLocalAddress()
                            && !address.isMulticastAddress() && !hosts.contains(address.getHostAddress())) hosts.add(address.getHostAddress());
                }
            }
        } catch (Exception ignored) { return ""; }
        Collections.sort(hosts);
        if (hosts.size() > 4) hosts.subList(4, hosts.size()).clear();
        return String.join(",", hosts);
    }

    static boolean localWifi(Context context, InetAddress address) {
        if (!(address instanceof Inet4Address)) return false;
        for (String host : localHosts(context).split(",")) if (host.equals(address.getHostAddress())) return true;
        return false;
    }

    static boolean onLink(Context context, InetAddress remote) {
        return localRoute(context, remote) != null;
    }

    private static InterfaceAddress localRoute(Context context, InetAddress remote) {
        if (!(remote instanceof Inet4Address)) return null;
        Set<String> local = new HashSet<>();
        Collections.addAll(local, localHosts(context).split(","));
        InterfaceAddress best = null;
        try {
            Enumeration<NetworkInterface> adapters = NetworkInterface.getNetworkInterfaces();
            while (adapters != null && adapters.hasMoreElements()) {
                for (InterfaceAddress route : adapters.nextElement().getInterfaceAddresses()) {
                    if (!(route.getAddress() instanceof Inet4Address) || !local.contains(route.getAddress().getHostAddress())) continue;
                    int prefix = route.getNetworkPrefixLength();
                    if (prefix < 1 || prefix > 32) continue;
                    int mask = -1 << (32 - prefix);
                    if ((ipv4(route.getAddress()) & mask) == (ipv4(remote) & mask)
                            && (best == null || prefix > best.getNetworkPrefixLength())) best = route;
                }
            }
        } catch (Exception ignored) { }
        return best;
    }

    private static int ipv4(InetAddress address) {
        byte[] bytes = address.getAddress();
        return (bytes[0] & 255) << 24 | (bytes[1] & 255) << 16 | (bytes[2] & 255) << 8 | bytes[3] & 255;
    }
}
