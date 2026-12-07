package dev.phoneserver.app

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Minimal read-only ISO9660 NoCloud disk. Contains password hashes, never plaintext. */
object SeedIso {
    fun write(file: File, userData: String, metaData: String) {
        val contents = listOf(userData.toByteArray(), metaData.toByteArray())
        val starts = listOf(21, 21+(contents[0].size+2047)/2048)
        val sectors = starts[1]+(contents[1].size+2047)/2048
        val image = ByteArray(sectors*2048)
        fun le16(pos: Int, v: Int) { ByteBuffer.wrap(image,pos,2).order(ByteOrder.LITTLE_ENDIAN).putShort(v.toShort()) }
        fun le32(pos: Int, v: Int) { ByteBuffer.wrap(image,pos,4).order(ByteOrder.LITTLE_ENDIAN).putInt(v) }
        fun be16(pos: Int, v: Int) { ByteBuffer.wrap(image,pos,2).order(ByteOrder.BIG_ENDIAN).putShort(v.toShort()) }
        fun be32(pos: Int, v: Int) { ByteBuffer.wrap(image,pos,4).order(ByteOrder.BIG_ENDIAN).putInt(v) }
        fun both16(pos: Int, v: Int) { le16(pos,v); be16(pos+2,v) }
        fun both32(pos: Int, v: Int) { le32(pos,v); be32(pos+4,v) }
        fun bytes(pos: Int, value: ByteArray) { value.copyInto(image,pos) }
        fun record(pos: Int, extent: Int, size: Int, id: ByteArray, dir: Boolean): Int {
            val length = 33+id.size+if(id.size%2==0) 1 else 0
            image[pos]=length.toByte(); both32(pos+2,extent); both32(pos+10,size)
            bytes(pos+18, byteArrayOf(126,12,7,0,0,0,0))
            image[pos+25]=if(dir) 2 else 0; both16(pos+28,1)
            image[pos+32]=id.size.toByte(); bytes(pos+33,id)
            return length
        }
        val p=16*2048
        image[p]=1; bytes(p+1,"CD001".toByteArray()); image[p+6]=1
        bytes(p+8,"PHONESERVER".padEnd(32).toByteArray()); bytes(p+40,"CIDATA".padEnd(32).toByteArray())
        both32(p+80,sectors); both16(p+120,1); both16(p+124,1); both16(p+128,2048)
        both32(p+132,10); le32(p+140,18); be32(p+148,19)
        record(p+156,20,2048,byteArrayOf(0),true); image[p+881]=1
        val end=17*2048; image[end]=255.toByte(); bytes(end+1,"CD001".toByteArray()); image[end+6]=1
        for (s in listOf(18,19)) {
            val off=s*2048; image[off]=1
            if(s==18) { le32(off+2,20); le16(off+6,1) } else { be32(off+2,20); be16(off+6,1) }
        }
        var r=20*2048
        r+=record(r,20,2048,byteArrayOf(0),true)
        r+=record(r,20,2048,byteArrayOf(1),true)
        contents.forEachIndexed { i,data ->
            r+=record(r,starts[i],data.size,(if(i==0) "USER-DATA;1" else "META-DATA;1").toByteArray(),false)
            bytes(starts[i]*2048,data)
        }
        file.writeBytes(image)
    }
}
