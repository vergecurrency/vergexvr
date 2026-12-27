# Verge PQ Wallet Recovery Profile v1

Profile identifier: `verge-pq-hd-v1`. This is a wallet recovery convention,
not a change to Verge consensus or address encoding. Implementations must pass
the shared vectors before issuing addresses under this profile.

## Recovery Input

Use the existing BIP39 mnemonic and its optional BIP39 passphrase, with BIP39
NFKD normalization and PBKDF2-HMAC-SHA512 (2048 iterations) to obtain the
canonical 64-byte BIP39 seed.
An app's unlock PIN/password is not automatically a BIP39 passphrase. Keep
existing legacy BIP32/BIP44 derivation unchanged. Other mnemonic formats must
not silently be interpreted as BIP39.

The historical Android library did not normalize Unicode passphrases. Legacy
recovery and master-key verification retain that behavior to preserve existing
coins. PQ recovery separately normalizes the same words and passphrase as
specified by BIP39, so equivalent Unicode spellings derive identical PQ keys.
When unlocking an existing legacy wallet, enter the original passphrase spelling
so its legacy master-key verification succeeds. See the Unicode regression vector.

18 BIP39 words encode 192 bits of entropy and remain usable; expanding them
into longer key material does not add entropy. Existing independently generated
PQ keys, including random keys in Core wallet.dat, are not recovered by an
unrelated mnemonic. Moving legacy coins to PQ protection requires a confirmed
on-chain transaction.

## Derivation

All strings below are their exact ASCII bytes without terminators. Integers
are unsigned 32-bit big-endian. Account and address indexes range from 0
through 2147483647. Branch 0 is receiving; branch 1 is change. HKDF means
RFC 5869 HKDF-HMAC-SHA-512; output lengths below are byte lengths.

1. `master = HKDF-Extract("Verge/PQWallet/Recovery/v1", bip39_seed)`.
2. `account_info = "Verge/PQWallet/Account/v1" || network_id || genesis || account_index`.
3. `account_seed = HKDF-Expand(master, account_info, 64)`.
4. `signing = HKDF-Extract("Verge/PQWallet/MLDSA44/v1", account_seed)`.
5. `key_seed = HKDF-Expand(signing, "key" || branch || address_index, 32)`.
6. Import `key_seed` as the FIPS 204 ML-DSA-44 key-generation seed. This is
   not Dilithium, HashML-DSA, or a SHA-512 digest passed as a private key.

`genesis` is the 32 bytes decoded from the conventional displayed genesis
hash, in that order (not reversed). Network IDs are 1 mainnet, 2 public
testnet, 3 regtest. Binding the genesis separates chains with different genesis blocks.
Resets that retain the same genesis also retain the same recovery namespace.
The profile version and algorithm labels must never be silently redefined.
Future algorithms require a new purpose/domain and explicit wallet support.

Derive directly from the BIP39 seed, never from a classical public key,
extended public key, or an ECDSA child private key. A classical extended
public key cannot derive these PQ addresses. PQ watch-only exports contain
public scripts/keys and derivation metadata, not account seeds.

## Core Compatibility

ML-DSA-44 public keys are 1312 bytes and signatures 2420 bytes. The key ID is
double SHA-256 of Core serialization of the string `Verge/PQKey/MLDSA44/v1`
followed by the public-key vector; both lengths use canonical CompactSize.
The 32 digest bytes, without reversal, form the PQ address payload. Use
Core's non-witness Bech32m encoding and network HRP. Single-key scripts are
`OP_3 PUSH32 key_id OP_NOP4`; multisig policy destinations are a separate type.

Coinbase, proof-of-work/PQPoS headers, transaction replay markers, signature
domains and activation rules are independent of wallet key derivation.
Core remains responsible for consensus validation. A server must never
receive a mnemonic, BIP39 passphrase, account seed or signing seed.

## Persistence And Recovery

Store profile, network identity, account number, receiving/change indexes
and public lookahead metadata. Encrypt account seeds with authenticated
encryption whenever the wallet is encrypted. Do not issue an address until
the associated state is durably saved. Unlock is required to extend the
public lookahead. Signing imports and clears a temporary child key. Sequential
recovery may explicitly unlock a separate, memory-only account discovery root
for at most five minutes. It expires automatically and is cleared when the app
goes into the background or switches wallets; it is never serialized or used
as a signing cache. Reopen discovery explicitly if the scan exhausts that window.

The Android wallet stores this state in a versioned account metadata field
inside wallet format 4. Older app versions must reject that file rather than
discard the PQ state. Existing legacy-only wallet files remain readable.
Back up the complete encrypted wallet before downgrading or moving devices.

Before PoS, native PQ transaction signatures bind network ID and height zero.
After PoS they bind the pinned activation height, the PoS replay hash domain,
the replay-protected transaction version and SIGHASH_ALL | 0x40. In both phases
they also commit the spent amount and use Core's exact ML-DSA transaction context.

Discovery scans receiving and change branches independently with a default
gap limit of 20 and bounded batches. Restore all existing legacy accounts
as well as PQ accounts; allow explicit account/index-range recovery if a
wallet issued larger gaps. Never infer that an unused address is lost or
change a recovered address's derivation. A full encrypted wallet backup
preserves labels, issued-but-unused indexes and discovery metadata that a
mnemonic alone cannot encode. PQ multisig recovery also requires the policy
and cosigner public-key metadata.

Check the recovered seed against the wallet's existing classical master
public key/chain code before enabling PQ on a wallet with a previously
configured BIP39 passphrase. Never guess a different passphrase or create a
second unrelated PQ account when the supplied one does not match.

## Acceptance

Require independent derivation vectors, Core/OpenSSL verification of Java
ML-DSA keys/signatures, restore-after-reinstall tests, encrypted persistence,
and Core acceptance of signed payments before public release. Keep legacy
wallets recoverable and do not silently fall back to classical protection
when a PQ operation or server capability check fails.

## Android Verification

Run `./gradlew :core:test :wallet:testStandardDebugUnitTest` for recovery,
encrypted persistence, mixed legacy/PQ signing, fees and wire-format checks.
Build the app and device tests with
`./gradlew :wallet:assembleStandardDebug :wallet:assembleStandardDebugAndroidTest`.
The debug build is unshrunk so the test runner can access complete runtime
dependencies; release builds remain shrunk and should be built separately.

`com.vergepay.wallet.pq.PqPlatformTest` exercises ML-DSA-44, AES-GCM,
Unicode recovery and address navigation on Android's actual runtime.
`PqReceiveUiTest` additionally verifies preparation-height gating, wrong-password
handling, PQ/legacy selection, new addresses and incompatible connections.
The latter refuses an existing wallet and requires the instrumentation argument
`-e pqDisposable true` on a **fresh disposable emulator**, never a user's device.
Use an explicit `adb -s <disposable-serial>` and the runner
`com.vergepay.wallet.test/androidx.test.runner.AndroidJUnitRunner`.
Disable the emulator's networking: these tests use public, unfunded fixtures
and simulated capability readiness, not a real ElectrumX connection or broadcasts.
The optional `-e pqScreenshots true` writes public receive-screen captures under
the target app's external `files/pq-ui-tests` directory.

All builds default to mainnet. **Settings → Use testnet** switches networks and
restarts the app. Each network keeps its own wallet. Settings is also available
before wallet creation or recovery.

PQ controls appear once the wallet observes the network's PQ spending height
(mainnet block 9,759,120 or testnet block 1). Receiving and spending also require
a matching server capability response. Mainnet's later PoS transition at
9,780,000 is separate. StealthPQ requires a compatible ElectrumX index and
becomes available with PQ payments on mainnet at block 9,759,120 and on testnet
at block 5,000. Each network has its own StealthPQ keys and receiving code.
A JVM test or successful APK build alone does not establish compatibility with
a live server. Verify Java-created payments against Core on an isolated test
chain before deployment. Single-key PQ spending is implemented; paying a PQ
multisig destination does not provide multisig key custody or cosigning UI.
