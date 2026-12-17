package com.vulnops.platform.importset;

import com.vulnops.common.Msg;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CoderResult;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import org.springframework.stereotype.Component;

/** 파일 → 임시 행 (P-14 §4). 형식은 정의가 정하고 요청의 Content-Type은 보지 않는다. */
@Component
class ImportParser {

  private static final Charset MS949 = Charset.forName("MS949");

  private final ImportProperties limits;

  ImportParser(ImportProperties limits) {
    this.limits = limits;
  }

  List<ParsedRow> parse(byte[] content, ImportFormat format) {
    if (content.length == 0) {
      throw ImportErrors.parse(Msg.of("server.import.empty"));
    }
    if (binary(content)) {
      throw ImportErrors.parse(Msg.of("server.import.binary"));
    }
    if (format.columns().size() > limits.maxColumns()) {
      throw ImportErrors.limit(Msg.of("server.import.columnsTooMany", limits.maxColumns()));
    }
    RowCollector out = new RowCollector(limits, format.splitColumn());
    switch (format.type()) {
      case CSV ->
          CsvParser.parse(decode(content, format.charset()), format, limits.maxColumns(), out);
      case XML -> XmlRowParser.parse(content, format, out);
      case JSON -> JsonRowParser.parse(withoutBom(content), format, out);
    }
    return out.rows();
  }

  /** NUL 바이트(UTF-16 포함)나 압축 파일의 머리 */
  private static boolean binary(byte[] b) {
    if (b.length > 1
        && ((b[0] == 'P' && b[1] == 'K' && b.length > 2 && b[2] < 0x20)
            || (b[0] == 0x1f && b[1] == (byte) 0x8b))) {
      return true;
    }
    for (byte x : b) {
      if (x == 0) {
        return true;
      }
    }
    return false;
  }

  private static String decode(byte[] content, String charset) {
    boolean ms949 = "ms949".equals(charset);
    ByteBuffer in = ByteBuffer.wrap(ms949 ? content : withoutBom(content));
    CharsetDecoder decoder =
        (ms949 ? MS949 : StandardCharsets.UTF_8)
            .newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT);
    CharBuffer out = CharBuffer.allocate(in.remaining() + 1);
    CoderResult r = decoder.decode(in, out, true);
    if (r.isError()) {
      int line = 1;
      for (int i = 0; i < in.position(); i++) {
        line += in.get(i) == '\n' ? 1 : 0;
      }
      throw ImportErrors.parse(Msg.of("server.import.encoding", line, ms949 ? "MS949" : "UTF-8"));
    }
    return out.flip().toString();
  }

  private static byte[] withoutBom(byte[] b) {
    boolean bom =
        b.length >= 3 && b[0] == (byte) 0xEF && b[1] == (byte) 0xBB && b[2] == (byte) 0xBF;
    return bom ? Arrays.copyOfRange(b, 3, b.length) : b;
  }
}
