package com.pycher.ui.components

import com.pycher.data.wallet.WalletInfo
import java.math.BigDecimal
import java.math.BigInteger
import java.math.RoundingMode

/** "0x1234…abcd" — THE inline address truncation, everywhere an address is shown. */
fun shortAddress(addr: String): String =
    if (addr.length >= 12) "${addr.take(6)}…${addr.takeLast(4)}" else addr

/** A wallet's display name: its user-given name, falling back to the short address. ONE rule for every list. */
val WalletInfo.displayName: String get() = name.ifBlank { shortAddress(address) }

/** Wei → ETH for FEE lines: exactly zero → "0"; a sub-micro fee → "<0.000001"; else up to 6 decimals
 *  (HALF_UP — a fee is an estimate, nearest is honest), trailing zeros trimmed, plain notation. */
fun fmtEthFromWei(wei: BigInteger): String {
    if (wei.signum() == 0) return "0"
    val eth = BigDecimal(wei).movePointLeft(18).setScale(6, RoundingMode.HALF_UP).stripTrailingZeros()
    return if (eth.signum() == 0) "<0.000001" else eth.toPlainString()
}

/** A human asset AMOUNT (balance/total) for display: FLOOR to [scale] decimals — a shown balance is deliberately
 *  never MORE than the real value — trailing zeros trimmed, always plain notation ("0.0000001", never "1E-7"). */
fun fmtAmount(v: BigDecimal, scale: Int = 8): String {
    val r = v.setScale(scale, RoundingMode.FLOOR).stripTrailingZeros()
    return if (r.signum() == 0) "0" else r.toPlainString()
}
