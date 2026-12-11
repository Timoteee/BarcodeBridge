package app.barcodebridge.local;

import com.google.zxing.*;
import com.google.zxing.common.BitMatrix;
import java.util.*;

public class BatchCheck {
    static void paint(byte[] frame,int width,BarcodeFormat format,String text,int x,int y,int w,int h)throws Exception{
        BitMatrix m=new MultiFormatWriter().encode(text,format,w,h);
        for(int r=0;r<h;r++)for(int c=0;c<w;c++)frame[(y+r)*width+x+c]=(byte)(m.get(c,r)?0:255);
    }
    static void verify(boolean ok,String message){if(!ok)throw new AssertionError(message);}
    public static void main(String[] args)throws Exception{
        int width=1200,height=800;
        byte[] frame=new byte[width*height];Arrays.fill(frame,(byte)255);
        paint(frame,width,BarcodeFormat.CODE_128,"000123",30,50,500,130);
        paint(frame,width,BarcodeFormat.EAN_13,"4006381333931",630,500,530,130);
        paint(frame,width,BarcodeFormat.QR_CODE,"ignore-this",700,25,200,200);
        List<BatchScan.Code> codes=BatchScan.read(frame,width,height);
        verify(codes.size()==3,"Found "+codes.size()+" codes, expected 3");
        Map<String,BatchPlan.Entry<String>> entries=new HashMap<>();
        BatchPlan<String> plan=new BatchPlan<>(codes);
        for(BatchPlan.Entry<String> e:plan.entries)entries.put(e.code.value,e);
        BatchPlan.Entry<String> one=entries.get("000123"),two=entries.get("4006381333931"),ignored=entries.get("ignore-this");
        verify(one!=null&&two!=null&&ignored!=null,"Expected all exact payloads, including leading zeros");
        verify(plan.pending()==0&&plan.next()==null,"No default writes");
        verify(plan.assign(one,"Inventory!C42",String::equalsIgnoreCase),"Assign first");
        verify(!plan.assign(two,"inventory!c42",String::equalsIgnoreCase),"Reject duplicate cell");
        verify(plan.assign(two,"Parts!B2",String::equalsIgnoreCase),"Assign a different sheet");
        verify(plan.assign(ignored,"Parts!D2",String::equalsIgnoreCase),"Assign optional code");
        plan.clear(ignored);
        verify(plan.pending()==2,"Two writes ready, one unselected");
        Set<BatchPlan.Entry<String>> saved=new HashSet<>();
        while (plan.next()!=null) {BatchPlan.Entry<String> e=plan.next();saved.add(e);e.saved=true;}
        verify(saved.equals(new HashSet<>(Arrays.asList(one,two))),"Only assigned codes saved");
        System.out.println("Mixed UPC-family, Code 128 and QR capture: passed; assignment, duplicate prevention, clearing and skipping unselected codes: passed.");
    }
}
