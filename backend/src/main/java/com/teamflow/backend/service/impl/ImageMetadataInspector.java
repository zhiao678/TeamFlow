package com.teamflow.backend.service.impl;

import com.teamflow.backend.common.exception.BusinessException;
import com.teamflow.backend.common.exception.ErrorCode;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

final class ImageMetadataInspector {
    private static final long MAX_PIXELS = 20_000_000L;
    private static final byte[] PNG_SIGNATURE = {
            (byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10
    };

    private ImageMetadataInspector() {
    }

    static ImageMetadata inspect(byte[] bytes) {
        if (isPng(bytes)) {
            return png(bytes);
        }
        if (isJpeg(bytes)) {
            return jpeg(bytes);
        }
        if (isWebp(bytes)) {
            return webp(bytes);
        }
        throw invalid("only JPEG, PNG and WEBP images are supported");
    }

    private static boolean isPng(byte[] bytes) {
        return bytes.length >= PNG_SIGNATURE.length
                && Arrays.equals(Arrays.copyOf(bytes, PNG_SIGNATURE.length), PNG_SIGNATURE);
    }

    private static ImageMetadata png(byte[] bytes) {
        if (bytes.length < 33 || readInt32(bytes, 8, ByteOrder.BIG_ENDIAN) != 13
                || !ascii(bytes, 12, "IHDR")) {
            throw invalid("invalid PNG header");
        }
        int width = readInt32(bytes, 16, ByteOrder.BIG_ENDIAN);
        int height = readInt32(bytes, 20, ByteOrder.BIG_ENDIAN);
        validateDimensions(width, height);
        return new ImageMetadata("image/png", width, height);
    }

    private static boolean isJpeg(byte[] bytes) {
        return bytes.length >= 4 && (bytes[0] & 0xff) == 0xff && (bytes[1] & 0xff) == 0xd8
                && (bytes[2] & 0xff) == 0xff;
    }

    private static ImageMetadata jpeg(byte[] bytes) {
        int offset = 2;
        while (offset < bytes.length) {
            while (offset < bytes.length && (bytes[offset] & 0xff) != 0xff) {
                offset++;
            }
            while (offset < bytes.length && (bytes[offset] & 0xff) == 0xff) {
                offset++;
            }
            if (offset >= bytes.length) {
                break;
            }
            int marker = bytes[offset++] & 0xff;
            if (marker == 0xd9 || marker == 0xda) {
                break;
            }
            if (marker == 0x01 || (marker >= 0xd0 && marker <= 0xd7)) {
                continue;
            }
            if (offset + 2 > bytes.length) {
                break;
            }
            int segmentLength = readUnsignedShort(bytes, offset);
            if (segmentLength < 2 || offset + segmentLength > bytes.length) {
                break;
            }
            if (isStartOfFrame(marker)) {
                if (segmentLength < 7) {
                    break;
                }
                int height = readUnsignedShort(bytes, offset + 3);
                int width = readUnsignedShort(bytes, offset + 5);
                validateDimensions(width, height);
                return new ImageMetadata("image/jpeg", width, height);
            }
            offset += segmentLength;
        }
        throw invalid("invalid JPEG image data");
    }

    private static boolean isStartOfFrame(int marker) {
        return marker >= 0xc0 && marker <= 0xcf
                && marker != 0xc4 && marker != 0xc8 && marker != 0xcc;
    }

    private static boolean isWebp(byte[] bytes) {
        return bytes.length >= 12 && ascii(bytes, 0, "RIFF") && ascii(bytes, 8, "WEBP");
    }

    private static ImageMetadata webp(byte[] bytes) {
        long riffSize = Integer.toUnsignedLong(readInt32(bytes, 4, ByteOrder.LITTLE_ENDIAN));
        if (riffSize + 8 != bytes.length) {
            throw invalid("invalid WEBP container size");
        }
        int offset = 12;
        int width = 0;
        int height = 0;
        boolean imageChunkFound = false;
        while (offset + 8 <= bytes.length) {
            String chunk = new String(bytes, offset, 4, java.nio.charset.StandardCharsets.US_ASCII);
            long chunkLength = Integer.toUnsignedLong(readInt32(bytes, offset + 4, ByteOrder.LITTLE_ENDIAN));
            long dataStartLong = (long) offset + 8;
            long dataEndLong = dataStartLong + chunkLength;
            long paddedEndLong = dataEndLong + (chunkLength & 1);
            if (dataEndLong > bytes.length || paddedEndLong > bytes.length) {
                throw invalid("truncated WEBP chunk");
            }
            int dataStart = (int) dataStartLong;
            int chunkSize = (int) chunkLength;
            if ("VP8X".equals(chunk) && chunkSize >= 10) {
                width = readUnsigned24LittleEndian(bytes, dataStart + 4) + 1;
                height = readUnsigned24LittleEndian(bytes, dataStart + 7) + 1;
                validateDimensions(width, height);
            } else if ("VP8L".equals(chunk) && chunkSize >= 5) {
                if ((bytes[dataStart] & 0xff) != 0x2f) {
                    throw invalid("invalid WEBP lossless header");
                }
                int b1 = bytes[dataStart + 1] & 0xff;
                int b2 = bytes[dataStart + 2] & 0xff;
                int b3 = bytes[dataStart + 3] & 0xff;
                int b4 = bytes[dataStart + 4] & 0xff;
                width = 1 + b1 + ((b2 & 0x3f) << 8);
                height = 1 + ((b2 >>> 6) & 0x03) + (b3 << 2) + ((b4 & 0x0f) << 10);
                imageChunkFound = true;
            } else if ("VP8 ".equals(chunk) && chunkSize >= 10) {
                if ((bytes[dataStart + 3] & 0xff) != 0x9d
                        || (bytes[dataStart + 4] & 0xff) != 0x01
                        || (bytes[dataStart + 5] & 0xff) != 0x2a) {
                    throw invalid("invalid WEBP lossy header");
                }
                width = readUnsignedShortLittleEndian(bytes, dataStart + 6) & 0x3fff;
                height = readUnsignedShortLittleEndian(bytes, dataStart + 8) & 0x3fff;
                imageChunkFound = true;
            }
            offset = (int) paddedEndLong;
        }
        if (offset != bytes.length || !imageChunkFound || width == 0 || height == 0) {
            throw invalid("WEBP image data is missing");
        }
        validateDimensions(width, height);
        return new ImageMetadata("image/webp", width, height);
    }

    private static int readUnsigned24LittleEndian(byte[] bytes, int offset) {
        return (bytes[offset] & 0xff)
                | ((bytes[offset + 1] & 0xff) << 8)
                | ((bytes[offset + 2] & 0xff) << 16);
    }

    private static int readUnsignedShortLittleEndian(byte[] bytes, int offset) {
        return (bytes[offset] & 0xff) | ((bytes[offset + 1] & 0xff) << 8);
    }

    private static int readUnsignedShort(byte[] bytes, int offset) {
        return ((bytes[offset] & 0xff) << 8) | (bytes[offset + 1] & 0xff);
    }

    private static int readInt32(byte[] bytes, int offset, ByteOrder order) {
        return ByteBuffer.wrap(bytes, offset, 4).order(order).getInt();
    }

    private static boolean ascii(byte[] bytes, int offset, String text) {
        if (offset + text.length() > bytes.length) {
            return false;
        }
        for (int index = 0; index < text.length(); index++) {
            if (bytes[offset + index] != (byte) text.charAt(index)) {
                return false;
            }
        }
        return true;
    }

    private static void validateDimensions(int width, int height) {
        if (width <= 0 || height <= 0 || (long) width * height > MAX_PIXELS) {
            throw invalid("image dimensions are invalid or exceed 20 megapixels");
        }
    }

    private static BusinessException invalid(String message) {
        return new BusinessException(ErrorCode.INVALID_REQUEST, message);
    }

    record ImageMetadata(String contentType, int width, int height) {
    }
}
