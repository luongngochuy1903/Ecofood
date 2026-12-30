package com.ecofood.app.customer;

import static com.ecofood.app.customer.CustomerFixtures.*;
import static org.junit.jupiter.api.Assertions.*;

import com.ecofood.app.customer.controller.ExternalCustomerController;
import com.ecofood.app.customer.security.CustomerReceiptTokens;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import java.io.ByteArrayInputStream;
import java.util.Base64;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

class ExternalCustomerQrTest {
  ExternalCustomerController controller =
      new ExternalCustomerController(settings(), new CustomerReceiptTokens(settings()));

  @Test
  void getReturnsThePortalUrlAndAQrPngThatDecodesBackToIt() throws Exception {
    var body = controller.qr().getBody();

    assertNotNull(body);
    assertEquals(settings().base() + "/customer", body.loginUrl());

    var image = ImageIO.read(new ByteArrayInputStream(Base64.getDecoder().decode(body.qrPngBase64())));
    var source = new RGBLuminanceSource(image.getWidth(), image.getHeight(),
        image.getRGB(0, 0, image.getWidth(), image.getHeight(), null, 0, image.getWidth()));
    assertEquals(body.loginUrl(),
        new MultiFormatReader().decode(new BinaryBitmap(new HybridBinarizer(source))).getText());
  }

  @Test
  void repeatedCallsAreIdenticalBecauseTheGetCarriesNoCallerState() {
    assertEquals(controller.qr().getBody(), controller.qr().getBody());
  }
}
