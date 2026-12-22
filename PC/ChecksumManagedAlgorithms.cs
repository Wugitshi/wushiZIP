using System.Buffers.Binary;
using System.Numerics;

namespace WushiZip;

/// <summary>Streaming SHAKE128/SHAKE256 sponge with fixed output lengths for checksum files.</summary>
internal sealed class ShakeAccumulator
{
    private static readonly ulong[] RoundConstants =
    [
        0x0000000000000001, 0x0000000000008082, 0x800000000000808A, 0x8000000080008000,
        0x000000000000808B, 0x0000000080000001, 0x8000000080008081, 0x8000000000008009,
        0x000000000000008A, 0x0000000000000088, 0x0000000080008009, 0x000000008000000A,
        0x000000008000808B, 0x800000000000008B, 0x8000000000008089, 0x8000000000008003,
        0x8000000000008002, 0x8000000000000080, 0x000000000000800A, 0x800000008000000A,
        0x8000000080008081, 0x8000000000008080, 0x0000000080000001, 0x8000000080008008
    ];
    private static readonly int[] Rotation =
    [
         0,  1, 62, 28, 27,
        36, 44,  6, 55, 20,
         3, 10, 43, 25, 39,
        41, 45, 15, 21,  8,
        18,  2, 61, 56, 14
    ];

    private readonly ulong[] state = new ulong[25];
    private readonly byte[] block;
    private readonly int rate;
    private readonly int outputLength;
    private int buffered;

    public ShakeAccumulator(int strength, int outputLength)
    {
        rate = strength switch { 128 => 168, 256 => 136, _ => throw new ArgumentOutOfRangeException(nameof(strength)) };
        this.outputLength = outputLength;
        block = new byte[rate];
    }

    public void Append(ReadOnlySpan<byte> data)
    {
        while (!data.IsEmpty)
        {
            int copied = Math.Min(rate - buffered, data.Length);
            data[..copied].CopyTo(block.AsSpan(buffered));
            buffered += copied; data = data[copied..];
            if (buffered == rate) { Absorb(block); Array.Clear(block); buffered = 0; }
        }
    }

    public byte[] Finish()
    {
        block[buffered] ^= 0x1F;
        block[rate - 1] ^= 0x80;
        Absorb(block); Permute();
        byte[] digest = new byte[outputLength]; int written = 0;
        while (written < digest.Length)
        {
            int count = Math.Min(rate, digest.Length - written);
            for (int i = 0; i < count; i++) digest[written + i] = (byte)(state[i >> 3] >> ((i & 7) * 8));
            written += count;
            if (written < digest.Length) Permute();
        }
        return digest;
    }

    private void Absorb(ReadOnlySpan<byte> data)
    {
        for (int i = 0; i < rate / 8; i++) state[i] ^= BinaryPrimitives.ReadUInt64LittleEndian(data[(i * 8)..]);
    }

    private void Permute()
    {
        Span<ulong> columns = stackalloc ulong[5];
        Span<ulong> temp = stackalloc ulong[25];
        for (int round = 0; round < RoundConstants.Length; round++)
        {
            for (int x = 0; x < 5; x++) columns[x] = state[x] ^ state[x + 5] ^ state[x + 10] ^ state[x + 15] ^ state[x + 20];
            for (int x = 0; x < 5; x++)
            {
                ulong delta = columns[(x + 4) % 5] ^ BitOperations.RotateLeft(columns[(x + 1) % 5], 1);
                for (int y = 0; y < 25; y += 5) state[x + y] ^= delta;
            }
            for (int y = 0; y < 5; y++)
                for (int x = 0; x < 5; x++)
                    temp[y + 5 * ((2 * x + 3 * y) % 5)] = BitOperations.RotateLeft(state[x + 5 * y], Rotation[x + 5 * y]);
            for (int y = 0; y < 5; y++)
                for (int x = 0; x < 5; x++)
                    state[x + 5 * y] = temp[x + 5 * y] ^ (~temp[(x + 1) % 5 + 5 * y] & temp[(x + 2) % 5 + 5 * y]);
            state[0] ^= RoundConstants[round];
        }
    }
}

/// <summary>Streaming SM3 implementation used for the NanaZip-compatible SM3 checksum.</summary>
internal sealed class Sm3Accumulator
{
    private readonly uint[] state =
    [
        0x7380166F, 0x4914B2B9, 0x172442D7, 0xDA8A0600,
        0xA96F30BC, 0x163138AA, 0xE38DEE4D, 0xB0FB0E4E
    ];
    private readonly byte[] block = new byte[64];
    private int buffered;
    private ulong totalBytes;

    public void Append(ReadOnlySpan<byte> data)
    {
        totalBytes += (ulong)data.Length;
        while (!data.IsEmpty)
        {
            int copied = Math.Min(64 - buffered, data.Length);
            data[..copied].CopyTo(block.AsSpan(buffered));
            buffered += copied;
            data = data[copied..];
            if (buffered == 64) { Compress(block); buffered = 0; }
        }
    }

    public byte[] Finish()
    {
        ulong bitLength = totalBytes * 8;
        block[buffered++] = 0x80;
        if (buffered > 56)
        {
            Array.Clear(block, buffered, 64 - buffered);
            Compress(block);
            buffered = 0;
        }
        Array.Clear(block, buffered, 56 - buffered);
        BinaryPrimitives.WriteUInt64BigEndian(block.AsSpan(56), bitLength);
        Compress(block);

        byte[] digest = new byte[32];
        for (int i = 0; i < state.Length; i++)
            BinaryPrimitives.WriteUInt32BigEndian(digest.AsSpan(i * 4), state[i]);
        return digest;
    }

    private void Compress(ReadOnlySpan<byte> input)
    {
        Span<uint> words = stackalloc uint[68];
        Span<uint> mixed = stackalloc uint[64];
        for (int i = 0; i < 16; i++) words[i] = BinaryPrimitives.ReadUInt32BigEndian(input[(i * 4)..]);
        for (int i = 16; i < 68; i++)
        {
            uint value = words[i - 16] ^ words[i - 9] ^ RotateLeft(words[i - 3], 15);
            words[i] = value ^ RotateLeft(value, 15) ^ RotateLeft(value, 23) ^ RotateLeft(words[i - 13], 7) ^ words[i - 6];
        }
        for (int i = 0; i < 64; i++) mixed[i] = words[i] ^ words[i + 4];

        uint a = state[0], b = state[1], c = state[2], d = state[3];
        uint e = state[4], f = state[5], g = state[6], h = state[7];
        unchecked
        {
            for (int j = 0; j < 64; j++)
            {
                uint constant = j < 16 ? 0x79CC4519u : 0x7A879D8Au;
                uint a12 = RotateLeft(a, 12);
                uint ss1 = RotateLeft(a12 + e + RotateLeft(constant, j), 7);
                uint ss2 = ss1 ^ a12;
                uint ff = j < 16 ? a ^ b ^ c : (a & b) | (a & c) | (b & c);
                uint gg = j < 16 ? e ^ f ^ g : (e & f) | (~e & g);
                uint tt1 = ff + d + ss2 + mixed[j];
                uint tt2 = gg + h + ss1 + words[j];
                d = c; c = RotateLeft(b, 9); b = a; a = tt1;
                h = g; g = RotateLeft(f, 19); f = e;
                e = tt2 ^ RotateLeft(tt2, 9) ^ RotateLeft(tt2, 17);
            }
            state[0] ^= a; state[1] ^= b; state[2] ^= c; state[3] ^= d;
            state[4] ^= e; state[5] ^= f; state[6] ^= g; state[7] ^= h;
        }
    }

    private static uint RotateLeft(uint value, int count) => (value << count) | (value >> (32 - count));
}
