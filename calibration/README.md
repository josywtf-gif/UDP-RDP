# Preflight calibration
The sender negotiates hardware modes, tests the selected native video transport with synthetic 60 Hz access units and IDR-like bursts, and locks video bitrate, codec and target frame rate for the session. UDP is tested with three parity shards; TCP uses its native framing. The receiver opens a temporary, token-scoped native worker before START and closes it before acknowledging preflightClose. No decoder or capture surface is needed during this test.

The measured stable payload rate is reduced by a 25% reserve and a 2 Mbit/s audio/control reserve. This is a conservative heuristic, not a guarantee against changing radio conditions. The legacy XOR path is retained; its preflight uses native UDP as an approximation. Manual mode rejects insufficient measured capacity rather than silently reducing bitrate. Rotation and error recovery can recreate codecs, but retain the locked bitrate and target FPS/codec. Frame pacing, IDR recovery, limited FEC and network pacing remain dynamic. Both APKs must support preflight schema 1; video wire format is unchanged.

Run `gradle :calibration:testReleaseUnitTest` for profile-selection tests.
