/**
 * Note: This license has also been called the “Simplified BSD License” and the “FreeBSD License”.
 *
 * Copyright 2024-2026 UNIITY POC: Volker Voß, Federal Armed Forces of Germany
 *
 * Redistribution and use in source and binary forms, with or without modification, are permitted
 * provided that the following conditions are met:
 *
 * 1. Redistributions of source code must retain the above copyright notice, this list of
 * conditions and the following disclaimer.
 *
 * 2. Redistributions in binary form must reproduce the above copyright notice, this list of
 * conditions and the following disclaimer in the documentation and/or other materials provided with
 * the distribution.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS “AS IS” AND ANY EXPRESS OR
 * IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE IMPLIED WARRANTIES OF MERCHANTABILITY AND
 * FITNESS FOR A PARTICULAR PURPOSE ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT HOLDER OR
 * CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR
 * CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR
 * SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY
 * THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING NEGLIGENCE OR
 * OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY
 * OF SUCH DAMAGE.
 */
package de.bundeswehr.uniity.sedapexpress.utils;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Base64;
import java.util.zip.DeflaterOutputStream;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import de.bundeswehr.uniity.sedapexpress.messages.SEDAPExpressMessage;
import de.bundeswehr.uniity.sedapexpress.messages.TEXT;

public class CompressUtilsTest {

	@Test
	void testMessageCompression() {

		TEXT text = (TEXT) SEDAPExpressMessage.deserialize("TEXT;63;0195238E15AD;324E;S;TRUE;;;1;NONE;\"This is an alert!\";1000");

		String compressedMessage = CompressUtils.compressMessage(text);

		Assertions.assertNotNull(compressedMessage);
		Assertions.assertEquals(text.toString(), CompressUtils.decompressMessage(compressedMessage).toString());

	}

	@Test
	void testMessageDecompression() {

		TEXT text = (TEXT) CompressUtils.decompressMessage("C3GNCLE2M7Y2MLQ0NTK2cDU0dXSxNjYycbUOtg4JCnW1trY2tPbz93O1VgrJyCxWAKLEPIXEnNSiEkUla0MDAwMA");

		Assertions.assertEquals("TEXT;63;0195238E15AD;324E;S;TRUE;;;01;NONE;\"This is an alert!\";1000", text.toString());
	}

	@Test
	void invalidBase64ReturnsNull() {
		Assertions.assertNull(CompressUtils.decompressMessage("not valid base64%%%"));
	}

	@Test
	void decompressionRejectsPayloadsAboveConfiguredLimit() throws IOException {
		byte[] oversized = new byte[CompressUtils.MAX_DECOMPRESSED_SIZE + 1];
		try (var deflater = new CompressUtils.RawDeflater()) {

			ByteArrayOutputStream output = new ByteArrayOutputStream();
			try (DeflaterOutputStream stream = new DeflaterOutputStream(output, deflater)) {
				stream.write(oversized);
			}
			String compressed = Base64.getEncoder().encodeToString(output.toByteArray());
			Assertions.assertNull(CompressUtils.decompressMessage(compressed));
		}
	}


    @Test
    void preservesAnUnchangedReceivedWireMessage() throws IOException {
        String wire = "CONTACT;01;0191C643A8AF;TESTA;U;;;100;FALSE;53.32;8.11;0";
        SEDAPExpressMessage parsed = SEDAPExpressMessage.deserialize(wire);
        String compressed = CompressUtils.compressMessage(parsed);
        Assertions.assertEquals(wire, CompressUtils.decompressMessage(compressed).getReceivedWireText());
    }
}
