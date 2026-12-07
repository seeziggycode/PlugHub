import sys, json
sys.path.insert(0, '/tmp/ref/kasa')
from kasa.transports.xortransport import XorEncryption
from kasa.transports.klaptransport import KlapEncryptionSession, KlapTransport, KlapTransportV2
from kasa.credentials import Credentials
out = {}
q = '{"system":{"get_sysinfo":{}}}'
out['xor_query_tcp'] = XorEncryption.encrypt(q).hex()
resp = '{"system":{"get_sysinfo":{"alias":"Lamp","relay_state":1,"mac":"50:C7:BF:01:02:03","deviceId":"8006ABCDEF"}}}'
out['xor_resp_plain'] = resp
out['xor_resp_cipher'] = XorEncryption.encrypt(resp)[4:].hex()
creds = Credentials('user@example.com', 'hunter2')
out['auth_v1'] = KlapTransport.generate_auth_hash(creds).hex()
out['auth_v2'] = KlapTransportV2.generate_auth_hash(creds).hex()
ls = bytes(range(16)); rs = bytes(range(16, 32))
out['local_seed'] = ls.hex(); out['remote_seed'] = rs.hex()
a2 = KlapTransportV2.generate_auth_hash(creds)
out['hs1_v2'] = KlapTransportV2.handshake1_seed_auth_hash(ls, rs, a2).hex()
out['hs2_v2'] = KlapTransportV2.handshake2_seed_auth_hash(ls, rs, a2).hex()
a1 = KlapTransport.generate_auth_hash(creds)
out['hs1_v1'] = KlapTransport.handshake1_seed_auth_hash(ls, rs, a1).hex()
out['hs2_v1'] = KlapTransport.handshake2_seed_auth_hash(ls, rs, a1).hex()
sess = KlapEncryptionSession(ls, rs, a2)
msg = '{"method":"get_device_info","request_time_milis":1700000000000,"terminal_uuid":"abc"}'
payload, seq = sess.encrypt(msg)
out['klap_msg'] = msg; out['klap_payload'] = payload.hex(); out['klap_seq'] = seq
# decrypt a device response that uses the same seq/iv
dev = KlapEncryptionSession(ls, rs, a2)
resp_plain = '{"error_code":0,"result":{"device_on":true}}'
rp, rseq = dev.encrypt(resp_plain)
out['klap_resp_plain'] = resp_plain; out['klap_resp_payload'] = rp.hex()
out['kasa_default_v2'] = KlapTransportV2.generate_auth_hash(Credentials('kasa@tp-link.net','kasaSetup')).hex()
print(json.dumps(out, indent=1))
