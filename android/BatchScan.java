package app.barcodebridge.local;

import java.util.*;
import com.google.zxing.*;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.multi.GenericMultipleBarcodeReader;
import com.google.zxing.multi.qrcode.QRCodeMultiReader;

final class BatchScan {
    static final int LIMIT=24;
    static final class Code {
        final String value,format;
        final ResultPoint[] points;
        Code(String value,String format,ResultPoint[] points){this.value=value;this.format=format;this.points=points;}
        boolean located(){return points!=null&&points.length>0;}
    }
    private static final Map<DecodeHintType,Object> HINTS=Collections.singletonMap(DecodeHintType.TRY_HARDER, Boolean.TRUE);

    static List<Code> read(byte[] y,int w,int h) {
        LinkedHashMap<String,Code> found=new LinkedHashMap<>();
        pass(found,y,w,h,false,h);
        byte[] rotated=new byte[w*h];
        for(int r=0;r<h;r++)for(int c=0;c<w;c++)rotated[c*h+h-1-r]=y[r*w+c];
        pass(found,rotated,h,w,true,h);
        ArrayList<Result> angled=new ArrayList<>();
        if(found.size()<LIMIT)AngleScan.scan(y,w,h,false,found.keySet(),angled);
        collect(found,angled.toArray(new Result[0]),0,0,false,h);
        return new ArrayList<>(found.values());
    }
    private static void collect(Map<String,Code> out,Result[] results,int x,int y,boolean rotated,int originalH){
        for(Result r:results){
            String value=r.getText();
            if(value==null||value.isEmpty())continue;
            String key=(r.getBarcodeFormat()==BarcodeFormat.EAN_13&&value.startsWith("0"))
                ?BarcodeFormat.UPC_A+"\u0000"+value.substring(1):r.getBarcodeFormat()+"\u0000"+value;
            if(out.size()>=LIMIT&&!out.containsKey(key))continue;
            ResultPoint[] raw=r.getResultPoints();
            ArrayList<ResultPoint> points=new ArrayList<>();
            if(raw!=null)for(ResultPoint p:raw)if(p!=null){
                float a=p.getX()+x,b=p.getY()+y;
                points.add(rotated?new ResultPoint(b,originalH-1-a):new ResultPoint(a,b));
            }
            Code old=out.get(key);
            if(old==null||(!old.located()&&!points.isEmpty()))
                out.put(key,new Code(value,r.getBarcodeFormat().toString(),points.toArray(new ResultPoint[0])));
        }
    }
    private static void pass(Map<String,Code> out,byte[] y,int w,int h,boolean rotated,int originalH){
        BinaryBitmap bitmap=new BinaryBitmap(new HybridBinarizer(new PlanarYUVLuminanceSource(y,w,h,0,0,w,h,false)));
        try {collect(out,new QRCodeMultiReader().decodeMultiple(bitmap,HINTS),0,0,rotated,originalH);} catch (ReaderException ignored){}
        GenericMultipleBarcodeReader multi=new GenericMultipleBarcodeReader(new MultiFormatReader());
        try{collect(out,multi.decodeMultiple(bitmap,HINTS),0,0,rotated,originalH);}catch(ReaderException ignored){}
        // Separated 1-D codes can be missed by the full-frame center scan.
        for(int row=0;row<3&&out.size()<LIMIT;row++)for(int col=0;col<3&&out.size()<LIMIT;col++){
            int x=col*w/5, z=row*h/5;
            int ww=(col==2?w:x+w*3/5)-x, hh=(row==2?h:z+h*3/5)-z;
            if(ww>=40&&hh>=40)try{collect(out,multi.decodeMultiple(bitmap.crop(x,z,ww,hh),HINTS),x,z,rotated,originalH);}catch(ReaderException ignored){}
        }
    }
}
