package com.limelight.htpc;

import android.annotation.TargetApi;
import android.media.Image;
import android.os.Build;

import java.nio.ByteBuffer;

// Turns, crops and scales a camera picture in one pass
@TargetApi(Build.VERSION_CODES.LOLLIPOP)
class UprightPicture {
    // Fills nv21 (width x height) with the middle of the picture, turned clockwise by 0, 90, 180 or 270 degrees
    static void fill(Image image, int turn, byte[] nv21, int width, int height) {
        Image.Plane[] planes = image.getPlanes();
        int[] columns = new int[width];
        int[] rows = new int[height];
        map(image.getWidth(), image.getHeight(), turn, width, height, columns, rows);
        boolean sideways = turn % 180 != 0;

        copyPlane(planes[0], columns, rows, sideways, 1, nv21, 0, 1);
        copyPlane(planes[2], columns, rows, sideways, 2, nv21, width * height, 2);
        copyPlane(planes[1], columns, rows, sideways, 2, nv21, width * height + 1, 2);
    }

    // For each output column and row, the source coordinate it reads. A quarter turn makes output columns read source
    // rows and output rows read source columns
    static void map(int sourceWidth, int sourceHeight, int turn, int width, int height, int[] columns, int[] rows) {
        boolean sideways = turn % 180 != 0;
        int uprightWidth = sideways ? sourceHeight : sourceWidth;
        int uprightHeight = sideways ? sourceWidth : sourceHeight;

        int cropWidth = Math.min(uprightWidth, uprightHeight * width / height);
        int cropHeight = Math.min(uprightHeight, uprightWidth * height / width);
        int left = (uprightWidth - cropWidth) / 2;
        int top = (uprightHeight - cropHeight) / 2;

        for (int column = 0; column < width; column++) {
            int position = left + column * cropWidth / width;
            columns[column] = turn == 90 || turn == 180 ? uprightWidth - 1 - position : position;
        }
        for (int row = 0; row < height; row++) {
            int position = top + row * cropHeight / height;
            rows[row] = turn == 180 || turn == 270 ? uprightHeight - 1 - position : position;
        }
    }

    private static void copyPlane(Image.Plane plane, int[] columns, int[] rows, boolean sideways, int step,
                                  byte[] output, int offset, int outputStride) {
        ByteBuffer buffer = plane.getBuffer();
        byte[] source = new byte[buffer.remaining()];
        buffer.get(source);
        int columnStride = sideways ? plane.getRowStride() : plane.getPixelStride();
        int rowStride = sideways ? plane.getPixelStride() : plane.getRowStride();
        for (int row = 0; row < rows.length; row += step) {
            int rowStart = rows[row] / step * rowStride;
            for (int column = 0; column < columns.length; column += step) {
                output[offset] = source[rowStart + columns[column] / step * columnStride];
                offset += outputStride;
            }
        }
    }
}
