package com.pycher.data.wallet

import org.web3j.crypto.Credentials
import org.web3j.crypto.Hash
import org.web3j.crypto.Sign
import org.web3j.utils.Numeric
import java.math.BigInteger

/**
 * Pure Seaport 1.6 order encoding for OpenSea listings — the EIP-712 order hash + digest to sign, plus the ERC-721
 * approval / getCounter / cancel calldata. Hand-encoded (no web3j FunctionEncoder/StructuredDataEncoder, which R8
 * strips in release — like the rest of the app). No I/O; [MarketEngine] does the reads/sends/HTTP.
 *
 * SAFETY: OpenSea re-derives the order hash from the POSTed parameters and checks the signature recovers to the
 * offerer, so a mis-encoded order is REJECTED, never accepted with wrong terms — a bad encoding can't sell an NFT
 * at the wrong price. On-chain [seaportCancelCalldata] can only cancel orders signed by msg.sender.
 */
object Seaport {
    // Seaport 1.6 — same deterministic address on Ethereum + Base.
    const val ADDRESS = "0x0000000000000068F116a894984e2DB1123eB395"
    // The OpenSea conduit (the operator that moves the NFT on a sale) + its conduit key.
    const val OPENSEA_CONDUIT = "0x1E0049783F008A0085193E00003D00cd54003c71"
    const val OPENSEA_CONDUIT_KEY = "0x0000007b02230091a7ed01230072f7006a004d60a8d4e71d599b8104250f0000"
    // OpenSea's fee recipient (the marketplace-fee consideration item).
    const val OPENSEA_FEE_RECIPIENT = "0x0000a26b00c1F0DF003000390027140000fAa719"
    // OpenSea's Signed Zone — some collections require RESTRICTED orders routed through it (creator-fee enforcement).
    const val OPENSEA_SIGNED_ZONE = "0x000056f7000000ece9003ca63978907a00ffd100"

    const val ZERO_ADDRESS = "0x0000000000000000000000000000000000000000"
    private val ZERO_HASH = "0x" + "0".repeat(64)

    const val ITEM_TYPE_NATIVE = 0 // ETH
    const val ITEM_TYPE_ERC721 = 2
    const val ORDER_TYPE_FULL_OPEN = 0
    const val ORDER_TYPE_FULL_RESTRICTED = 2

    // ── EIP-712 type strings (verbatim from Seaport; referenced structs appended alphabetically) ─────────────────
    private const val OFFER_ITEM_TYPE = "OfferItem(uint8 itemType,address token,uint256 identifierOrCriteria,uint256 startAmount,uint256 endAmount)"
    private const val CONSIDERATION_ITEM_TYPE = "ConsiderationItem(uint8 itemType,address token,uint256 identifierOrCriteria,uint256 startAmount,uint256 endAmount,address recipient)"
    private const val ORDER_COMPONENTS_TYPE =
        "OrderComponents(address offerer,address zone,OfferItem[] offer,ConsiderationItem[] consideration,uint8 orderType,uint256 startTime,uint256 endTime,bytes32 zoneHash,uint256 salt,bytes32 conduitKey,uint256 counter)" +
            CONSIDERATION_ITEM_TYPE + OFFER_ITEM_TYPE
    private const val EIP712_DOMAIN_TYPE = "EIP712Domain(string name,string version,uint256 chainId,address verifyingContract)"

    private val OFFER_ITEM_TYPEHASH = keccak(OFFER_ITEM_TYPE)
    private val CONSIDERATION_ITEM_TYPEHASH = keccak(CONSIDERATION_ITEM_TYPE)
    private val ORDER_COMPONENTS_TYPEHASH = keccak(ORDER_COMPONENTS_TYPE)
    private val EIP712_DOMAIN_TYPEHASH = keccak(EIP712_DOMAIN_TYPE)

    /** One consideration line: an amount of [token] (native ETH when the zero address) to [recipient]. */
    data class Consideration(val itemType: Int, val token: String, val identifier: BigInteger, val amount: BigInteger, val recipient: String)

    /**
     * A single-NFT ETH listing. [consideration] sums to the buyer-paid price (seller proceeds + fees). Immutable —
     * carried through sign → POST → the local store → on-chain cancel so all three describe the SAME order.
     */
    data class Order(
        val offerer: String,
        val nftContract: String,
        val tokenId: BigInteger,
        val consideration: List<Consideration>,
        val startTime: Long,
        val endTime: Long,
        val salt: BigInteger,
        val counter: BigInteger,
        val chainId: Long,
        /** FULL_OPEN by default; a collection that needs OpenSea's Signed Zone uses FULL_RESTRICTED + [zone]. */
        val orderType: Int = ORDER_TYPE_FULL_OPEN,
        val zone: String = ZERO_ADDRESS,
    ) {
        val zoneHash: String get() = ZERO_HASH
        val conduitKey: String get() = OPENSEA_CONDUIT_KEY
    }

    // ── words ───────────────────────────────────────────────────────────────────────────────────────────────────
    private fun uintWord(v: BigInteger): String { require(v.signum() >= 0 && v.bitLength() <= 256); return v.toString(16).padStart(64, '0') }
    private fun uintWord(v: Long): String = uintWord(BigInteger.valueOf(v))
    private fun addrWord(a: String): String {
        val hex = a.removePrefix("0x").lowercase()
        require(hex.length == 40 && hex.all { it in "0123456789abcdef" }) { "bad address $a" }
        return hex.padStart(64, '0')
    }
    private fun bytes32Word(h: String): String { val x = h.removePrefix("0x").lowercase(); require(x.length == 64); return x }
    private fun keccak(s: String): String = Numeric.toHexString(Hash.sha3(s.toByteArray(Charsets.US_ASCII)))
    private fun keccakHex(hexBody: String): String = Numeric.toHexString(Hash.sha3(Numeric.hexStringToByteArray("0x$hexBody")))

    // ── EIP-712 struct hashes ─────────────────────────────────────────────────────────────────────────────────────
    /** The single offered NFT (startAmount = endAmount = 1). */
    private fun offerHash(o: Order): String {
        val item = OFFER_ITEM_TYPEHASH.removePrefix("0x") +
            uintWord(ITEM_TYPE_ERC721.toLong()) + addrWord(o.nftContract) + uintWord(o.tokenId) + uintWord(1L) + uintWord(1L)
        val itemStruct = keccakHex(item).removePrefix("0x")
        return keccakHex(itemStruct) // array-of-structs = keccak(concat of the one item's struct hash)
    }

    private fun considerationHash(o: Order): String {
        val items = o.consideration.joinToString("") { c ->
            val body = CONSIDERATION_ITEM_TYPEHASH.removePrefix("0x") +
                uintWord(c.itemType.toLong()) + addrWord(c.token) + uintWord(c.identifier) +
                uintWord(c.amount) + uintWord(c.amount) + addrWord(c.recipient)
            keccakHex(body).removePrefix("0x")
        }
        return keccakHex(items)
    }

    /** The EIP-712 struct hash of the OrderComponents. */
    private fun orderHash(o: Order): String {
        val body = ORDER_COMPONENTS_TYPEHASH.removePrefix("0x") +
            addrWord(o.offerer) + addrWord(o.zone) +
            offerHash(o).removePrefix("0x") + considerationHash(o).removePrefix("0x") +
            uintWord(o.orderType.toLong()) + uintWord(o.startTime) + uintWord(o.endTime) +
            bytes32Word(o.zoneHash) + uintWord(o.salt) + bytes32Word(o.conduitKey) + uintWord(o.counter)
        return keccakHex(body)
    }

    private fun domainSeparator(chainId: Long): String {
        val body = EIP712_DOMAIN_TYPEHASH.removePrefix("0x") +
            keccak("Seaport").removePrefix("0x") + keccak("1.6").removePrefix("0x") +
            uintWord(chainId) + addrWord(ADDRESS)
        return keccakHex(body)
    }

    /** The 32-byte EIP-712 digest to sign: keccak(0x1901 ‖ domainSeparator ‖ orderHash). */
    fun digest(o: Order): ByteArray {
        val h = "1901" + domainSeparator(o.chainId).removePrefix("0x") + orderHash(o).removePrefix("0x")
        return Hash.sha3(Numeric.hexStringToByteArray("0x$h"))
    }

    /** Sign [o]'s digest with [creds] → the 65-byte (r‖s‖v, v∈{27,28}) 0x-hex signature OpenSea wants. */
    fun sign(o: Order, creds: Credentials): String {
        val sig = Sign.signMessage(digest(o), creds.ecKeyPair, false) // false = digest is already hashed, don't re-hash
        return Numeric.toHexString(sig.r) + Numeric.toHexStringNoPrefix(sig.s) + String.format("%02x", sig.v[0].toInt() and 0xFF)
    }

    // ── ERC-721 approval + Seaport reads/cancel calldata ─────────────────────────────────────────────────────────
    private const val IS_APPROVED_FOR_ALL = "0xe985e9c5"    // isApprovedForAll(address,address)
    private const val SET_APPROVAL_FOR_ALL = "0xa22cb465"   // setApprovalForAll(address,bool)
    private const val GET_COUNTER = "0xf07ec373"            // getCounter(address)

    fun isApprovedForAllCalldata(owner: String, operator: String): String =
        IS_APPROVED_FOR_ALL + addrWord(owner) + addrWord(operator)

    /** approve the OpenSea conduit to move the collection's NFTs on a sale (one-time per collection). */
    fun setApprovalForAllCalldata(operator: String, approved: Boolean): String =
        SET_APPROVAL_FOR_ALL + addrWord(operator) + uintWord(if (approved) 1L else 0L)

    fun getCounterCalldata(offerer: String): String = GET_COUNTER + addrWord(offerer)

    /**
     * `Seaport.cancel(OrderComponents[])` calldata for ONE order — the ABI encoding of a length-1 dynamic array of
     * the OrderComponents tuple (which itself holds the dynamic offer/consideration arrays). Cancels on-chain; only
     * the offerer (msg.sender) can cancel their own order, so a wrong/foreign order is a harmless revert.
     */
    fun cancelCalldata(o: Order): String {
        // OrderComponents tuple encoded as a dynamic tuple (has dynamic members): head has offsets for offer +
        // consideration; the two static-body arrays follow.
        val offerItem = uintWord(ITEM_TYPE_ERC721.toLong()) + addrWord(o.nftContract) + uintWord(o.tokenId) + uintWord(1L) + uintWord(1L)
        val offerArray = uintWord(1L) + offerItem // length + one 5-word item
        val considerationArray = uintWord(o.consideration.size.toLong()) + o.consideration.joinToString("") { c ->
            uintWord(c.itemType.toLong()) + addrWord(c.token) + uintWord(c.identifier) + uintWord(c.amount) + uintWord(c.amount) + addrWord(c.recipient)
        }
        // OrderComponents tuple head: 11 words. Static fields inline; offer + consideration are offsets from the
        // tuple's own start. Order of fields: offerer, zone, offer(off), consideration(off), orderType, startTime,
        // endTime, zoneHash, salt, conduitKey, counter.
        val headWords = 11
        val offerOffset = headWords * 32L
        val considerationOffset = offerOffset + (offerArray.length / 2)
        val tuple =
            addrWord(o.offerer) + addrWord(o.zone) +
                uintWord(offerOffset) + uintWord(considerationOffset) +
                uintWord(o.orderType.toLong()) + uintWord(o.startTime) + uintWord(o.endTime) +
                bytes32Word(o.zoneHash) + uintWord(o.salt) + bytes32Word(o.conduitKey) + uintWord(o.counter) +
                offerArray + considerationArray
        // Outer: cancel(OrderComponents[]) — a dynamic array (offset 0x20) of length 1 whose single dynamic element
        // is referenced by an offset (0x20 from the array-body start).
        val selector = "0xfd9f1e10" // cancel((address,address,(uint8,address,uint256,uint256,uint256)[],(uint8,address,uint256,uint256,uint256,address)[],uint8,uint256,uint256,bytes32,uint256,bytes32,uint256)[])
        val body = uintWord(32L) +           // offset to the array
            uintWord(1L) +                    // array length
            uintWord(32L) +                   // offset to element[0] (from the array-body start, after length)
            tuple
        return selector + body
    }
}
