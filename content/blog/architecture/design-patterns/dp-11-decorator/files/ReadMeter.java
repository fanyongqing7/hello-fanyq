import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;

/** 统计经过当前这一层的成功读取字节数。每个实验独占一个流，不与其他线程共享。 */
public final class ReadMeter extends FilterInputStream {
    // 只累计 read 返回的数据，不把 EOF、跳过的字节和未完成的读取算入结果。
    private long bytes;

    /** 接管内层流的读取与关闭。空委托在组装时直接报错，避免延迟到首次读取。 */
    ReadMeter(InputStream source) {
        super(java.util.Objects.requireNonNull(source, "缺少数据源"));
    }

    /** 返回 0 到 255 之间的字节或 EOF，底层异常原样传递给调用者。 */
    @Override
    public int read() throws IOException {
        // 先向内层请求数据，失败时本层没有交付任何字节。
        int value = super.read();
        // 零也代表有效字节，只有负值表示流结束。
        if (value >= 0) {
            bytes++;
        }
        return value;
    }

    /** 统计批量调用实际返回的长度。FilterInputStream 的单参数数组重载也会经过这里。 */
    @Override
    public int read(byte[] target, int offset, int length) throws IOException {
        // 沿用内层的范围校验、短读和异常语义，避免按请求长度高估。
        int n = super.read(target, offset, length);
        // 零长度读取和 EOF 都不会向调用者交付内容。
        if (n > 0) {
            bytes += n;
        }
        return n;
    }

    /** 用已知的五字节数据源复现预读，任一计数或返回值异常都抛出断言错误。 */
    public static void main(String[] args) throws IOException {
        // 外层统计交付量，内层统计向数据源读取的量。缓冲区故意小于总长度。
        ReadMeter inner = new ReadMeter(new ByteArrayInputStream(new byte[] {0, 1, 2, 3, 4}));
        // 只关闭最外层，由包装链向下传递 close。
        try (ReadMeter outer = new ReadMeter(new BufferedInputStream(inner, 4))) {
            // 首次读取的值为零，缓冲层还预取了三个后续字节。
            if (outer.read() != 0 || outer.bytes != 1 || inner.bytes != 4) {
                throw new AssertionError("首次读取的返回值或预读量异常");
            }
            System.out.println("第一次读取后，外层=" + outer.bytes + "，内层=" + inner.bytes);

            // 单参数重载先消费剩余缓冲，不应重复统计或误算为新的底层读取。
            if (outer.read(new byte[3]) != 3 || outer.bytes != 4 || inner.bytes != 4) {
                throw new AssertionError("批量读取计数异常");
            }
            // 请求两字节只剩一字节，继续读到 EOF 后，两层都只能累计五字节。
            if (outer.read(new byte[2], 0, 2) != 1 || outer.read() != -1
                    || outer.bytes != 5 || inner.bytes != 5) {
                throw new AssertionError("短读或 EOF 计数异常");
            }
            System.out.println("读到末尾后，外层=" + outer.bytes + "，内层=" + inner.bytes);
        }
    }
}
