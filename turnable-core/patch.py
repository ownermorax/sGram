def r(p,*prs):
    s=open(p).read()
    for a,b in prs:
        assert s.count(a)==1,(p,a,s.count(a)); s=s.replace(a,b)
    open(p,'w').write(s)
r('pkg/common/resolver.go',
 ('func resolverLookup(host string) ([]net.IP, time.Duration, error) {\n','func resolverLookup(host string) ([]net.IP, time.Duration, error) {\n\tif ips, ok, err := lookupHostDNS(host); ok {\n\t\treturn ips, defaultTTL, err\n\t}\n\n'),
 ('dialer := &net.Dialer{Timeout: 5 * time.Second}','dialer := &net.Dialer{Timeout: 5 * time.Second, Control: ProtectControl}'))
r('pkg/common/ping.go',('Proxy: HTTPProxy, ','Proxy: HTTPProxy, DialContext: ResolverDialContext(), '))
r('pkg/platform/turn/turn.go',('net.ListenUDP(network, nil)','common.ListenPacketProtected(network)'),('net.ListenPacket(network, "")','common.ListenPacketProtected(network)'))
