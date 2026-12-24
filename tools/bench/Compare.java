import java.awt.image.BufferedImage;
import java.io.File;
import java.util.Arrays;
import javax.imageio.ImageIO;

/**
 * java tools/bench/Compare.java A B [more...]: the pictures bench-N.png of the folders, each later folder against A. For each picture: how
 * many pixels differ by more than 2, 16 and 48 of 255 in a channel, the largest difference and where; DIFF-N.png in the later folder shows
 * them in white. A second run of the same build is the control: what differs there as well isn't the change under test.
 */
public class Compare {
	public static void main(String[] folders) throws Exception {
		for (int f = 1; f < folders.length; f++) {
			for (int i = 0; new File(folders[0], "bench-" + i + ".png").exists(); i++) {
				BufferedImage a = ImageIO.read(new File(folders[0], "bench-" + i + ".png")), b = ImageIO.read(new File(folders[f], "bench-" + i + ".png"));
				int w = a.getWidth(), h = a.getHeight(), max = 0, mx = 0, my = 0;
				if (b.getWidth() != w || b.getHeight() != h) {
					System.out.printf("%d: sizes differ%n", i);
					continue;
				}
				int[] p = a.getRGB(0, 0, w, h, null, 0, w), q = b.getRGB(0, 0, w, h, null, 0, w), over = new int[3], map = new int[w * h];
				for (int k = 0; k < p.length; k++) {
					int d = 0;
					for (int s = 0; s < 24; s += 8) d = Math.max(d, Math.abs((p[k] >> s & 255) - (q[k] >> s & 255)));
					if (d > 2) over[0]++;
					if (d > 16) over[1]++;
					if (d > 48) over[2]++;
					if (d > max) {
						max = d;
						mx = k % w;
						my = k / w;
					}
					map[k] = Math.min(255, d * 8) * 0x10101;
				}
				BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
				out.setRGB(0, 0, w, h, map, 0, w);
				ImageIO.write(out, "png", new File(folders[f], "DIFF-" + i + ".png"));
				System.out.printf("%s %d: %dx%d over 2: %.4f%%, over 16: %.4f%%, over 48: %.4f%%, largest %d at %d,%d%n", folders[f], i, w, h,
					100.0 * over[0] / p.length, 100.0 * over[1] / p.length, 100.0 * over[2] / p.length, max, mx, my);
			}
		}
	}
}
