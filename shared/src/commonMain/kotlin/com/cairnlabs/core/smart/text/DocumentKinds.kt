package com.cairnlabs.core.smart.text

/**
 * What kind of document a photo is, from the words already read from it (Owner 2026-12-24: ID cards in Smart features;
 * the rules after Marble Scan's document sorting, which is his). No model and nothing stored: worked out when the words
 * load, held as one bit set per photo, and wiped with them at the lock. Nothing is pulled out of the words: no ID number,
 * name or amount is kept or shown.
 *
 * Search takes the kind's own words: "id" or "id card" finds identity cards, "receipt", "bill", "invoice", "warranty",
 * "medical" or "prescription" the others, and "document" any of them.
 */
object DocumentKinds {
    const val ID = 1
    const val RECEIPT = 2
    const val BILL = 4
    const val INVOICE = 8
    const val WARRANTY = 16
    const val MEDICAL = 32
    const val ANY = ID or RECEIPT or BILL or INVOICE or WARRANTY or MEDICAL

    private fun f(vararg words: String): List<ByteArray> = words.map { TextFold.fold(it.encodeToByteArray()) }

    /** Any one of these marks an identity card. */
    private val idStrong = f(
        "aadhaar", "aadhar", "uidai", "unique identification authority", "income tax department", "permanent account number",
        "driving licence", "driving license", "driver license", "driver's license", "passport", "republic of india",
        "election commission", "elector photo identity", "voter id", "identity card", "national id", "residence permit",
        "government of india", "govt of india", "govt. of india",
    )
    private val idBirth = f("date of birth", "dob", "d.o.b", "birth date")
    private val idPerson = f("male", "female", "sex", "gender", "nationality", "father", "valid until", "expiry", "issued")

    private val receiptStrong = f("receipt", "thank you for shopping", "thank you for your purchase", "cash memo")
    private val receiptWeak = f("total", "subtotal", "sub total", "cash", "change", "qty", "gst", "cgst", "sgst", "vat", "card", "paid", "mrp", "items")
    private val billWords = f("amount due", "due date", "bill date", "bill no", "billing period", "bill amount", "pay by", "electricity", "broadband", "statement date")
    private val invoiceWords = f("invoice", "tax invoice", "invoice no", "gstin")
    private val warrantyWords = f("warranty", "guarantee", "guaranty")
    private val medicalStrong = f("prescription", "rx", "diagnosis", "discharge summary", "lab report", "pathology")
    private val medicalWeak = f("hospital", "clinic", "patient", "doctor", "dr.", "tablet", "tab ", "capsule", "mg", "dosage", "pharmacy", "medicine", "twice daily", "after food")

    private fun List<ByteArray>.count(lines: List<ByteArray>): Int = count { w -> lines.any { TextFold.contains(it, w) } }
    private fun List<ByteArray>.any(lines: List<ByteArray>): Boolean = any { w -> lines.any { TextFold.contains(it, w) } }

    /** The kinds [lines] (folded, one per line read) show. 0: none. */
    fun of(lines: List<ByteArray>): Int {
        if (lines.isEmpty()) return 0
        var k = 0
        if (idStrong.any(lines) || (idBirth.any(lines) && idPerson.any(lines))) k = k or ID
        if (receiptStrong.any(lines) || receiptWeak.count(lines) >= 3) k = k or RECEIPT
        if (billWords.count(lines) >= 2 || (TextFold.contains(lines.first(), f("bill")[0]) && billWords.any(lines))) k = k or BILL
        if (invoiceWords.any(lines)) k = k or INVOICE
        if (warrantyWords.any(lines)) k = k or WARRANTY
        if (medicalStrong.any(lines) || medicalWeak.count(lines) >= 2) k = k or MEDICAL
        return k
    }

    private val terms: Map<String, Int> = mapOf(
        "id" to ID, "ids" to ID, "idcard" to ID, "idcards" to ID, "identity" to ID, "card" to ID, "cards" to ID,
        "receipt" to RECEIPT, "receipts" to RECEIPT,
        "bill" to BILL, "bills" to BILL,
        "invoice" to INVOICE, "invoices" to INVOICE,
        "warranty" to WARRANTY, "warranties" to WARRANTY, "guarantee" to WARRANTY,
        "medical" to MEDICAL, "prescription" to MEDICAL, "prescriptions" to MEDICAL, "health" to MEDICAL,
        "document" to ANY, "documents" to ANY, "doc" to ANY, "docs" to ANY,
    )

    /** The kinds a folded search word asks for, or 0 when it names none. */
    fun asked(foldedWord: ByteArray): Int = terms[foldedWord.decodeToString()] ?: 0
}
