import com.google.zxing.*;
import com.google.zxing.common.*;
public class DecodeCheck {
 public static void main(String[] args) throws Exception {
  Object[][] cases={{BarcodeFormat.QR_CODE,"https://192.168.1.2:48721#AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA.BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB"},{BarcodeFormat.CODE_128,"000123"},{BarcodeFormat.EAN_13,"4006381333931"}};
  for(Object[] entry:cases){
   BarcodeFormat format=(BarcodeFormat)entry[0];String expected=(String)entry[1];
   BitMatrix image=new MultiFormatWriter().encode(expected,format,640,300);
   byte[] y=new byte[640*300];
   for(int r=0;r<300;r++)for(int c=0;c<640;c++)y[r*640+c]=(byte)(image.get(c,r)?0:255);
   PlanarYUVLuminanceSource src=new PlanarYUVLuminanceSource(y,640,300,0,0,640,300,false);
   String decoded=new MultiFormatReader().decode(new BinaryBitmap(new HybridBinarizer(src))).getText();
   if(!decoded.equals(expected))throw new Error(format+": "+decoded);
   System.out.println(format+": ok");
  }
 }
}
