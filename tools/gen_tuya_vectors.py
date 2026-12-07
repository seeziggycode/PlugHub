import sys, json, hmac, hashlib
sys.path.insert(0, '/tmp/ref/tt')
import tinytuya
from tinytuya.core import message_helper as MH, header as H, command_types as CT, crypto_helper as CH, udp_helper as UH
KEY = b'0123456789abcdef'
out = {}
def dev(ver):
    d = tinytuya.OutletDevice('bf0123456789abcdefgh', '192.0.2.10', KEY.decode(), version=ver)
    d.seqno = 1
    return d
ctrl = b'{"devId":"bf0123456789abcdefgh","uid":"bf0123456789abcdefgh","t":"1700000000","dps":{"1":true}}'
query = b'{"gwId":"bf0123456789abcdefgh","devId":"bf0123456789abcdefgh","uid":"bf0123456789abcdefgh","t":"1700000000"}'
for ver in (3.1, 3.3):
    d = dev(ver)
    out[f'v{ver}_control'] = d._encode_message(MH.MessagePayload(CT.CONTROL, ctrl)).hex()
    d.seqno = 2
    out[f'v{ver}_query'] = d._encode_message(MH.MessagePayload(CT.DP_QUERY, query)).hex()
# device response for 3.3: retcode 0 + "3.3"+12 zero + AES(json)
status = b'{"devId":"bf0123456789abcdefgh","dps":{"1":true,"19":1234,"20":2301}}'
enc = CH.AESCipher(KEY).encrypt(status, False)
resp = MH.TuyaMessage(7, CT.STATUS, 0, b'\0\0\0\0' + H.PROTOCOL_33_HEADER + enc, 0, True, H.PREFIX_55AA_VALUE, False)
out['v3.3_status_from_device'] = MH.pack_message(resp).hex()
# 3.4 / 3.5 negotiation
LN = b'0123456789abcdef'; RN = b'fedcba9876543210'
for ver in (3.4, 3.5):
    d = dev(ver)
    d.local_nonce = LN; d.remote_nonce=b''; d.local_key = d.real_local_key
    d.seqno = 1
    out[f'v{ver}_neg_start'] = d._encode_message(MH.MessagePayload(CT.SESS_KEY_NEG_START, LN)).hex() if ver==3.4 else None
    body = RN + hmac.new(KEY, LN, hashlib.sha256).digest()
    if ver == 3.4:
        p = CH.AESCipher(KEY).encrypt(body, False)
        rmsg = MH.TuyaMessage(100, CT.SESS_KEY_NEG_RESP, 0, b'\0\0\0\0' + p, 0, True, H.PREFIX_55AA_VALUE, False)
        raw = MH.pack_message(rmsg, hmac_key=KEY)
        out['v3.4_neg_resp_from_device'] = raw.hex()
        parsed = MH.unpack_message(raw, hmac_key=KEY)
    else:
        rmsg = MH.TuyaMessage(100, CT.SESS_KEY_NEG_RESP, 0, body, 0, True, H.PREFIX_6699_VALUE, b'abcdefghijkl')
        raw = MH.pack_message(rmsg, hmac_key=KEY)
        out['v3.5_neg_resp_from_device'] = raw.hex()
        parsed = MH.unpack_message(raw, hmac_key=KEY)
    step3 = d._negotiate_session_key_generate_step_3(parsed)
    d.seqno = 2
    if ver == 3.4:
        out['v3.4_neg_finish'] = d._encode_message(step3).hex()
    d._negotiate_session_key_generate_finalize()
    out[f'v{ver}_session_key'] = d.local_key.hex()
    c34 = b'{"protocol":5,"t":1700000000,"data":{"dps":{"1":false}}}'
    d.seqno = 3
    if ver == 3.4:
        out['v3.4_control_new'] = d._encode_message(MH.MessagePayload(CT.CONTROL_NEW, c34)).hex()
    else:
        # fixed IV via pack_message directly, same as _encode_message does
        payload = H.PROTOCOL_35_HEADER + c34
        m = MH.TuyaMessage(3, CT.CONTROL_NEW, None, payload, 0, True, H.PREFIX_6699_VALUE, b'0123456789ab')
        out['v3.5_control_new'] = MH.pack_message(m, hmac_key=d.local_key).hex()
        st = b'{"protocol":4,"t":1700000001,"data":{"dps":{"1":false}}}'
        m2 = MH.TuyaMessage(9, CT.STATUS, 0, H.PROTOCOL_35_HEADER + st, 0, True, H.PREFIX_6699_VALUE, b'ba9876543210')
        out['v3.5_status_from_device'] = MH.pack_message(m2, hmac_key=d.local_key).hex()
    if ver == 3.4:
        st = b'{"protocol":4,"t":1700000001,"data":{"dps":{"1":false}}}'
        p = CH.AESCipher(d.local_key).encrypt(H.PROTOCOL_34_HEADER + st, False)
        m2 = MH.TuyaMessage(9, CT.STATUS, 0, b'\0\0\0\0' + p, 0, True, H.PREFIX_55AA_VALUE, False)
        out['v3.4_status_from_device'] = MH.pack_message(m2, hmac_key=d.local_key).hex()
# UDP broadcasts
bc = b'{"ip":"192.168.1.50","gwId":"bf0123456789abcdefgh","active":2,"ability":0,"mode":0,"encrypt":true,"productKey":"keyabc","version":"3.3"}'
encb = CH.AESCipher(UH.udpkey).encrypt(bc, False)
out['udp_6667'] = MH.pack_message(MH.TuyaMessage(0, CT.UDP_NEW, 0, b'\0\0\0\0' + encb, 0, True, H.PREFIX_55AA_VALUE, False)).hex()
bc35 = bc.replace(b'"3.3"', b'"3.5"')
out['udp_7000'] = MH.pack_message(MH.TuyaMessage(0, CT.BOARDCAST_LPV34, 0, bc35, 0, True, H.PREFIX_6699_VALUE, b'000000000000'), hmac_key=UH.udpkey).hex()
out['udp_7000_decoded'] = UH.decrypt_udp(bytes.fromhex(out['udp_7000']))
out['udp_6667_decoded'] = UH.decrypt_udp(bytes.fromhex(out['udp_6667']))
out['udp_req_devinfo'] = MH.pack_message(MH.TuyaMessage(0, CT.REQ_DEVINFO, None, b'{"from":"app","ip":"192.168.1.2"}', 0, True, H.PREFIX_6699_VALUE, b'000000000000'), hmac_key=UH.udpkey).hex()
print(json.dumps(out, indent=1))
extra = {}
extra['v3.5_neg_start'] = MH.pack_message(MH.TuyaMessage(1, CT.SESS_KEY_NEG_START, None, LN, 0, True, H.PREFIX_6699_VALUE, b'0123456789ab'), hmac_key=KEY).hex()
extra['v3.5_neg_finish'] = MH.pack_message(MH.TuyaMessage(2, CT.SESS_KEY_NEG_FINISH, None, hmac.new(KEY, RN, hashlib.sha256).digest(), 0, True, H.PREFIX_6699_VALUE, b'0123456789ab'), hmac_key=KEY).hex()
out.update(extra)
open('/tmp/vecgen/tuya_vectors.json','w').write(json.dumps(out, indent=1))
