package com.distribution.mobile

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

internal fun shortTime(timestamp: String, use24Hour: Boolean, zone: ZoneId = ZoneId.systemDefault(),
    now: Instant = Instant.now()): String {
    val value = Instant.parse(timestamp).atZone(zone)
    val date = if (value.year == now.atZone(zone).year) "d MMM" else "d MMM yyyy"
    return value.format(DateTimeFormatter.ofPattern("$date, " + if (use24Hour) "HH:mm" else "h:mm a", Locale.ENGLISH))
}

internal fun reportMoney(amount: BigDecimal): String {
    val value = amount.abs().setScale(2, RoundingMode.HALF_UP).toPlainString()
    val (whole, fraction) = value.split(".")
    val ending = whole.takeLast(3)
    val leading = whole.dropLast(3).reversed().chunked(2).joinToString(",").reversed()
    val digits = if (leading.isEmpty()) ending else "$leading,$ending"
    return (if (amount.signum() < 0) "−" else "") + "₹$digits.$fraction"
}

internal fun reportMoney(amount: String): String = reportMoney(amount.toBigDecimal())

internal fun signed(value: BigDecimal, render: (BigDecimal) -> String = { it.toPlainString() }): String =
    (if (value.signum() < 0) "−" else if (value.signum() > 0) "+" else "") + render(value.abs())
