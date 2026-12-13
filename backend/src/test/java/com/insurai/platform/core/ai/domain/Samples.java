package com.insurai.platform.core.ai.domain;

/** Synthetic documents. Nothing here is a real person, hospital or invoice. */
public final class Samples {

    private Samples() {
    }

    public static final String BILL = String.join("\n",
            "ABC Hospital",
            "12, MG Road, Mumbai 400001",
            "TAX INVOICE",
            "Invoice No: INV-2026-001",
            "Bill Date: 12-10-2026",
            "Patient Name: Rahul Sharma",
            "Admission Date: 10-10-2026",
            "Discharge Date: 12-10-2026",
            "Room charges (2 days)      8,000.00",
            "Surgeon fees              25,000.00",
            "Medicines                  7,000.00",
            "Sub Total                 40,000.00",
            "GST                        5,000.00",
            "Grand Total             \u20B945,000.00");

    public static final String DISCHARGE = String.join("\n",
            "ABC Hospital",
            "DISCHARGE SUMMARY",
            "Patient Name: Rahul Sharma",
            "Date of Admission: 10-10-2026",
            "Date of Discharge: 12-10-2026",
            "Diagnosis at discharge: Acute appendicitis. Laparoscopic appendectomy performed.",
            "Condition at discharge: stable. Discharge advice: rest for two weeks.");

    public static final String PRESCRIPTION = String.join("\n",
            "Dr. A. Mehta, City Clinic",
            "Prescription",
            "Patient: Rahul Sharma",
            "Rx",
            "Tab. Paracetamol 500 mg twice daily after food",
            "Cap. Omeprazole 20 mg once daily");

    public static final String MODEL_JSON_OK = "{\"documentType\":\"MEDICAL_BILL\",\"hospitalName\":\"ABC Hospital\","
            + "\"invoiceNumber\":\"INV-2026-001\",\"billDate\":\"2026-10-12\",\"totalAmount\":45000,"
            + "\"currency\":\"INR\",\"patientName\":\"Rahul Sharma\"}";
}
