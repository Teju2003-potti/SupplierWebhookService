package com.domesly.supplierwebhook.service.enrichment;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LogisticsXmlParserTest {

    private final LogisticsXmlParser parser = new LogisticsXmlParser();

    @Test
    void parsesValidShipmentXml() {
        String xml = """
                <shipment>
                  <shipmentId>SHP-100</shipmentId>
                  <trackingNumber>TRK-99887766</trackingNumber>
                  <carrier>DHL Express</carrier>
                  <status>IN_TRANSIT</status>
                  <origin>Rotterdam, NL</origin>
                  <destination>Austin, US</destination>
                  <estimatedDelivery>2026-12-22T18:00:00Z</estimatedDelivery>
                </shipment>
                """;

        LogisticsShipmentInfo info = parser.parseShipmentXml(xml);
        assertThat(info.shipmentId()).isEqualTo("SHP-100");
        assertThat(info.trackingNumber()).isEqualTo("TRK-99887766");
        assertThat(info.carrier()).isEqualTo("DHL Express");
        assertThat(info.status()).isEqualTo("IN_TRANSIT");
        assertThat(info.origin()).isEqualTo("Rotterdam, NL");
        assertThat(info.destination()).isEqualTo("Austin, US");
        assertThat(info.estimatedDelivery()).isEqualTo("2026-12-22T18:00:00Z");
    }

    @Test
    void rejectsXxeDoctypePayloads() {
        String xxePayload = """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE shipment [
                  <!ENTITY xxe SYSTEM "file:///etc/passwd">
                ]>
                <shipment>
                  <shipmentId>SHP-100</shipmentId>
                  <trackingNumber>&xxe;</trackingNumber>
                  <carrier>DHL</carrier>
                  <status>IN_TRANSIT</status>
                </shipment>
                """;

        assertThatThrownBy(() -> parser.parseShipmentXml(xxePayload))
                .isInstanceOf(LogisticsApiException.class)
                .satisfies(ex -> assertThat(((LogisticsApiException) ex).getErrorType())
                        .isEqualTo(LogisticsApiException.ErrorType.INVALID_XML));
    }

    @Test
    void rejectsMalformedOrIncompleteXml() {
        assertThatThrownBy(() -> parser.parseShipmentXml("<shipment><unclosed>"))
                .isInstanceOf(LogisticsApiException.class)
                .satisfies(ex -> assertThat(((LogisticsApiException) ex).getErrorType())
                        .isEqualTo(LogisticsApiException.ErrorType.INVALID_XML));

        assertThatThrownBy(() -> parser.parseShipmentXml("<other><shipmentId>SHP-1</shipmentId></other>"))
                .isInstanceOf(LogisticsApiException.class)
                .satisfies(ex -> assertThat(((LogisticsApiException) ex).getErrorType())
                        .isEqualTo(LogisticsApiException.ErrorType.INVALID_XML));

        assertThatThrownBy(() -> parser.parseShipmentXml("<shipment><shipmentId>SHP-1</shipmentId></shipment>"))
                .isInstanceOf(LogisticsApiException.class)
                .satisfies(ex -> assertThat(((LogisticsApiException) ex).getErrorType())
                        .isEqualTo(LogisticsApiException.ErrorType.INVALID_XML));
    }
}
