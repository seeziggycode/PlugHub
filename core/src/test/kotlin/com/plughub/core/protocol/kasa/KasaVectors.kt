package com.plughub.core.protocol.kasa

/**
 * Vectors generated with python-kasa 0.13.0 (tools/gen_kasa_vectors.py). Credentials
 * user@example.com / hunter2, local seed 00..0f, remote seed 10..1f.
 */
@Suppress("MaxLineLength")
object KasaVectors {
    const val XOR_QUERY_TCP =
        "0000001dd0f281f88bff9af7d5ef94b6d1b4c09fec95e68fe187e8caf08bf68bf6"
    const val XOR_RESP_PLAIN =
        "{\"system\":{\"get_sysinfo\":{\"alias\":\"Lamp\",\"relay_state\":1,\"mac\":\"50:C7:BF:01:02:03\",\"deviceId\":\"8006ABCDEF\"}}}"
    const val XOR_RESP_CIPHER =
        "d0f281f88bff9af7d5ef94b6d1b4c09fec95e68fe187e8caf08ba9c8a4cdacdffdc7e5a9c8a5d5f7dbf98bee82e39ac5b6c2a3d7b290aa9bb795f899fad8e2c0f5c5ffbc8bb1f3b58fbf8eb484b68cbc8fad81a3c7a2d4bddebbf296b48eac94a494a2e3a1e2a6e3a587fa87fa"
    const val AUTH_V1 =
        "c365c2d8159d185d19139d3d3ef3d6db"
    const val AUTH_V2 =
        "b49b2da16ee8155335c944a908c08fb4d18ea952ca0f73b60c8f77d08642e781"
    const val LOCAL_SEED =
        "000102030405060708090a0b0c0d0e0f"
    const val REMOTE_SEED =
        "101112131415161718191a1b1c1d1e1f"
    const val HS1_V2 =
        "f55f1932e0bebe2e755839cf79f0ac918e136ae7038f9effbe21bf1285b3a1c2"
    const val HS2_V2 =
        "94bdb61c3b7f1fbe093dfc783d8dd91f8fb9141d0f99ccad01f0831c1c3dbcbe"
    const val HS1_V1 =
        "f38b5a8f75dc99643ed238d557b330563c40e6f4e9381e1ea7c808781e7721e9"
    const val HS2_V1 =
        "896a5d90b80b90f109801e2744a67c5da313fb7e1b124cf991dab8406fe4b960"
    const val KLAP_MSG =
        "{\"method\":\"get_device_info\",\"request_time_milis\":1700000000000,\"terminal_uuid\":\"abc\"}"
    const val KLAP_PAYLOAD =
        "0477e215a25aa8bdcc7b115d5afa2dc3784b4a378380283e257bd839721574e71b303cb7964666646cc7b197a94ec8b57adce03c4b7e2c16a63c7915b213f31c8340358db59e400b6cfb2c7aeb9076a69933607771c76cbed37c1e4ed4aa2361aac91962a4f9670f3b7eeef8e118a0b387205ac8c72dfeda78f779e35b998389"
    const val KLAP_SEQ = -1214602356
    const val KLAP_RESP_PLAIN =
        "{\"error_code\":0,\"result\":{\"device_on\":true}}"
    const val KLAP_RESP_PAYLOAD =
        "f4bfe129519ca7359c70ea3f53b043363d0775489b278cde7a6343c7171994b5be9010eb9d32817e6f67fcd3061326525b2f0b8c968a1cc6b80f3caf81ddf06b9bbffd1a4a3f283a0954b55617289bb1"
    const val KASA_DEFAULT_V2 =
        "49fc4839a2733ffbf464337648f65dc411778d4c03ec82c5e4cccc682163fa64"
}
