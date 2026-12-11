package app.barcodebridge.local;

import android.Manifest;
import android.app.*;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.hardware.Camera;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.net.*;
import java.io.*;
import java.security.MessageDigest;
import java.security.cert.*;
import java.util.*;
import java.util.concurrent.*;
import javax.net.ssl.*;
import org.json.*;
import com.google.zxing.*;

public class MainActivity extends Activity {
    private final ExecutorService network=Executors.newSingleThreadExecutor();
    private final ExecutorService decoder=Executors.newSingleThreadExecutor();
    private final MultiFormatReader reader=new MultiFormatReader();
    private LinearLayout root;
    private TextView status;
    private URL endpoint;
    private String secret, book="", sheet="";
    private SSLSocketFactory socketFactory;
    private JSONArray sheets, rows;
    private int row=1,col=1,maxRow=1048576,maxCol=16384;
    private Target selected;
    private HorizontalScrollView currentWide;
    private ScrollView currentTall;
    private int offsetX,offsetY;
    private Camera camera;
    private boolean scanning,busy;
    private volatile int scanId;
    private boolean pairing,batchCamera;
    private BatchPlan<Target> batch;
    private BatchPlan.Entry<Target> assigning;
    private String batchNotice="";
    private boolean captureInProgress;
    private boolean batchSaving;
    private boolean pickingCode;
    private int previewRotation;
    private String notice="";
    private static final int NAV=0xff173c33, INK=0xff12241f, LIGHT=0xfff0f5f2, PALE=0xffd8eade;

    static class Target {
        String sheet,token,text; int row,col; boolean occupied;
        Target(String sheet, int row,int col,JSONObject cell) {
            this.sheet=sheet;this.row=row;this.col=col;
            token=cell.optString("token");text=cell.optString("text");occupied=cell.optBoolean("occupied");
        }
        String label(){return sheet+"!"+letters(col)+row;}
    }

    @Override public void onCreate(Bundle b) {
        super.onCreate(b);
        if (Build.VERSION.SDK_INT>=23) getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        reader.setHints(Collections.singletonMap(DecodeHintType.TRY_HARDER,Boolean.TRUE));
        render();
    }
    @Override protected void onPause() {super.onPause(); if(scanning){ stopCamera(); scanning=false;render(); }}
    @Override protected void onDestroy() {stopCamera();network.shutdownNow();decoder.shutdownNow();super.onDestroy();}
    @Override public void onBackPressed(){if(pickingCode){pickingCode=false;render();}else if(scanning){stopCamera();scanning=false;render();}else if(assigning!=null&&!busy){assigning=null;render();}else if(batch!=null&&!busy){finishBatch();}else if(!busy)super.onBackPressed();}
    @Override public void onRequestPermissionsResult(int code,String[] p,int[] results) {
        super.onRequestPermissionsResult(code,p,results);
        if(code==1&&results.length>0&&results[0]==PackageManager.PERMISSION_GRANTED) openScanner(pairing,batchCamera);
        else toast("Allow camera access to scan. You can still enter a barcode manually.");
    }

    private int dp(int i){return Math.round(i*getResources().getDisplayMetrics().density);}
    private TextView label(String text,int size){
        TextView t=new TextView(this);t.setText(text);t.setTextSize(size);t.setTextColor(INK);t.setPadding(dp(8),dp(5),dp(8),dp(5));return t;
    }
    private Button button(String text,Runnable tap) {
        Button b=new Button(this);b.setText(text);b.setAllCaps(false);b.setTextColor(INK);
        b.setBackgroundTintList(ColorStateList.valueOf(PALE));b.setOnClickListener(v->tap.run());return b;
    }
    private void flex(LinearLayout l,View v){l.addView(v,new LinearLayout.LayoutParams(0,-2,1));}
    private LinearLayout line(){return new LinearLayout(this);}
    private void base(){
        root=new LinearLayout(this);root.setOrientation(1);root.setBackgroundColor(LIGHT);
        root.setOnApplyWindowInsetsListener((v,insets)->{
            v.setPadding(dp(12)+insets.getSystemWindowInsetLeft(),dp(6)+insets.getSystemWindowInsetTop(),dp(12)+insets.getSystemWindowInsetRight(),dp(8)+insets.getSystemWindowInsetBottom());return insets;
        });
        setContentView(root);root.requestApplyInsets();
        TextView h=label("Barcode Bridge",27);h.setTypeface(null,1);root.addView(h);
    }
    private void render(){
        if(isFinishing()||isDestroyed())return;
        base();
        if(batch!=null&&assigning==null){renderBatch();return;}
        if(endpoint==null){
            root.addView(label("Excel on your PC, scanner in your hand.",17));
            root.addView(label("Open BarcodeBridge.exe on Windows and choose your workbook. Connect both devices to the same trusted Wi-Fi or local network.",16));
            root.addView(button("Scan pairing QR",()->openScanner(true)));
            return;
        }
        root.addView(label(book.isEmpty()?"Connecting to Excel…":book,17));
        LinearLayout actions=line();
        if(assigning!=null)flex(actions,button("Back to codes",()->{if(!busy){assigning=null;render();}}));
        else flex(actions,button("Pair again",()->{if(!busy)openScanner(true);}));
        flex(actions,button("Refresh",()->{if(!busy){if(sheets==null)loadSheets();else loadRows();}}));
        root.addView(actions);
        status=label(notice,14);status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);root.addView(status);
        if(sheets==null||sheets.length()==0)return;
        LinearLayout controls=line();
        flex(controls,button(sheet+" ▾",()->chooseSheet()));
        flex(controls,button("Go to cell",()->jump()));
        root.addView(controls);
        LinearLayout nav=line();
        flex(nav,button("‹ Columns",()->navigate(row,Math.max(1,col-6))));
        flex(nav,button("Columns ›",()->navigate(row,Math.min(maxCol,col+6))));
        root.addView(nav);
        HorizontalScrollView wide=new HorizontalScrollView(this);
        currentWide=wide;
        ScrollView tall=new ScrollView(this);
        currentTall=tall;
        LinearLayout grid=new LinearLayout(this);grid.setOrientation(1);
        tall.addView(grid);wide.addView(tall);
        root.addView(wide,new LinearLayout.LayoutParams(-1,0,1));
        if(rows!=null&&rows.length()>0){
            LinearLayout heads=line();tile(heads,"#",44,PALE,null);
            JSONArray first=rows.optJSONArray(0);
            for(int c=0;c<first.length();c++)tile(heads,letters(col+c),104,PALE,null);
            grid.addView(heads);
            for(int r=0;r<rows.length();r++){
                LinearLayout one=line();JSONArray cells=rows.optJSONArray(r);
                tile(one,""+(row+r),44,PALE,null);
                for(int c=0;c<cells.length();c++){
                    Target t=new Target(sheet,row+r,col+c,cells.optJSONObject(c));
                    boolean chosen=selected!=null&&t.row==selected.row&&t.col==selected.col;
                    tile(one,t.text.isEmpty()?(t.occupied?"(formula)":"·"):t.text,104,chosen?0xffa8daba:Color.WHITE,()->select(t));
                    if(chosen)one.getChildAt(one.getChildCount()-1).setSelected(true);
                }
                grid.addView(one);
            }
            wide.post(()->wide.scrollTo(offsetX,0));
            tall.post(()->tall.scrollTo(0,offsetY));
        }
        LinearLayout page=line();
        flex(page,button("‹ Rows",()->navigate(Math.max(1,row-12),col)));
        flex(page,button("Rows ›",()->navigate(Math.min(maxRow,row+12),col)));
        root.addView(page);
        if(assigning!=null){
            root.addView(label("Tap a cell for "+assigning.code.value,16));
            return;
        }
        Button batchButton=button("Scan multiple barcodes",()->openScanner(false,true));
        batchButton.setEnabled(!busy);
        root.addView(batchButton);
        TextView target=label(selected==null?"Tap a cell to choose where the barcode goes.":"Selected: "+selected.label(),16);root.addView(target);
        LinearLayout write=line();
        Button scan=button("Scan barcode",()->openScanner(false));
        Button type=button("Enter text",()->manual());
        scan.setEnabled(selected!=null&&!busy);type.setEnabled(selected!=null&&!busy);
        if(scan.isEnabled()){scan.setBackgroundTintList(ColorStateList.valueOf(NAV));scan.setTextColor(Color.WHITE);}
        flex(write,scan);flex(write,type);root.addView(write);
        LinearLayout cellActions=line();
        Button copy=button("Copy text",()->readCellText(false));
        Button above=button("Copy from above",()->readCellText(true));
        copy.setEnabled(selected!=null&&!busy);above.setEnabled(selected!=null&&selected.row>1&&!busy);
        flex(cellActions,copy);flex(cellActions,above);
        Button clear=button("Clear cell",()->clearCell());
        clear.setEnabled(selected!=null&&selected.occupied&&!busy);
        flex(cellActions,clear);root.addView(cellActions);
    }
    private void tile(LinearLayout l,String value,int width,int color,Runnable tap){
        TextView t=label(value,14);t.setBackgroundColor(color);t.setMaxLines(2);t.setEllipsize(android.text.TextUtils.TruncateAt.END);t.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(dp(width),dp(42));p.setMargins(0,0,dp(1),dp(1));l.addView(t,p);
        if(tap!=null){t.setFocusable(true);t.setOnClickListener(v->tap.run());}
    }
    private void chooseSheet(){
        if(busy)return;
        String[] names=new String[sheets.length()];for(int i=0;i<names.length;i++)names[i]=sheets.optString(i);
        new AlertDialog.Builder(this).setTitle("Worksheet").setItems(names,(d,i)->{sheet=names[i];navigate(1,1);}).show();
    }
    private void jump(){
        if(busy)return;
        EditText input=new EditText(this);input.setSingleLine();input.setHint("For example: C42");
        new AlertDialog.Builder(this).setTitle("Go to cell").setView(input).setNegativeButton("Cancel",null)
          .setPositiveButton("Go",(d,w)->{
            String a=input.getText().toString().trim().toUpperCase(Locale.ROOT);
            if(!a.matches("[A-Z]{1,3}[1-9][0-9]{0,6}")){toast("Enter a cell like C42");return;}
            int i=0,c=0;while(Character.isLetter(a.charAt(i))){c=c*26+a.charAt(i)-'A'+1;i++;}
            int r=Integer.parseInt(a.substring(i));
            if(r>maxRow||c>maxCol){toast("Cell is outside this worksheet");return;}
            navigate(r,c);
          }).show();
    }
    private static String letters(int c){StringBuilder s=new StringBuilder();while(c>0){c--;s.insert(0,(char)('A'+c%26));c/=26;}return s.toString();}
    private void toast(String s){Toast.makeText(this,s,Toast.LENGTH_LONG).show();}
    private void select(Target t){if(!busy){offsetX=currentWide.getScrollX();offsetY=currentTall.getScrollY();
        if(assigning!=null){assignCell(t);return;}
        selected=t;render();}}
    private void navigate(int r,int c){if(busy)return;row=r;col=c;offsetX=offsetY=0;selected=null;rows=null;loadRows();}
    private JSONObject query(String action){JSONObject q=new JSONObject();try{q.put("action",action);}catch(Exception ignored){}return q;}
    private JSONObject cellQuery(String action,String tab,int r,int c){
        JSONObject q=query(action);try{q.put("sheet",tab).put("row",r).put("col",c);}catch(Exception ignored){}return q;
    }
    interface Answer {void done(JSONObject data);}
    private void request(JSONObject q, Answer answer){
        busy=true;
        network.execute(()->{
            JSONObject data;HttpsURLConnection connection=null;
            try{
                connection=(HttpsURLConnection)endpoint.openConnection(java.net.Proxy.NO_PROXY);
                connection.setSSLSocketFactory(socketFactory);
                connection.setHostnameVerifier((host,session)->endpoint.getHost().equals(host));
                connection.setConnectTimeout(5000);connection.setReadTimeout(12000);connection.setInstanceFollowRedirects(false);
                connection.setRequestMethod("POST");connection.setRequestProperty("Authorization","Bearer "+secret);
                connection.setRequestProperty("Content-Type","application/json; charset=utf-8");connection.setDoOutput(true);
                byte[] bytes=q.toString().getBytes("UTF-8");connection.setFixedLengthStreamingMode(bytes.length);
                try(OutputStream os=connection.getOutputStream()){os.write(bytes);}
                int code=connection.getResponseCode();
                try(InputStream in=code>=400?connection.getErrorStream():connection.getInputStream()){
                    if(in==null)throw new IOException("No reply");
                    ByteArrayOutputStream out=new ByteArrayOutputStream();byte[] buf=new byte[4096];int n;
                    while((n=in.read(buf))!=-1){out.write(buf,0,n);if(out.size()>128*1024)throw new IOException("Reply too large");}
                    data=new JSONObject(out.toString("UTF-8"));
                }
            }catch(Exception e){data=query("error");try{data.put("error","No confirmation from the PC. Check the receiver and Wi-Fi, then refresh to see what Excel saved.");}catch(Exception ignored){}}
            finally{if(connection!=null)connection.disconnect();}
            JSONObject result=data;runOnUiThread(()->{if(!isFinishing()&&!isDestroyed()){busy=false;answer.done(result);}});
        });
    }
    private void acceptPair(String text){
        try{
            URI u=new URI(text);
            if(!"https".equals(u.getScheme())||u.getUserInfo()!=null||u.getQuery()!=null||(!u.getPath().isEmpty()&&!"/".equals(u.getPath()))||u.getPort()!=48721)throw new Exception();
            String ip=u.getHost(),key=u.getFragment();
            if(ip==null||!ip.matches("(?:[0-9]{1,3}\\.){3}[0-9]{1,3}")||!InetAddress.getByName(ip).isSiteLocalAddress()||key==null||!key.matches("[A-Za-z0-9_-]{32}\\.[A-Za-z0-9_-]{43}"))throw new Exception();
            byte[] pin=android.util.Base64.decode(key.substring(33),android.util.Base64.URL_SAFE|android.util.Base64.NO_WRAP|android.util.Base64.NO_PADDING);
            X509TrustManager trust=new X509TrustManager(){
                public X509Certificate[] getAcceptedIssuers(){return new X509Certificate[0];}
                public void checkClientTrusted(X509Certificate[] x,String a)throws CertificateException{throw new CertificateException();}
                public void checkServerTrusted(X509Certificate[] x,String a)throws CertificateException{
                    try{if(x==null||x.length==0||!MessageDigest.isEqual(pin,MessageDigest.getInstance("SHA-256").digest(x[0].getEncoded())))throw new CertificateException("Receiver does not match QR");
                        x[0].checkValidity();
                    }catch(java.security.GeneralSecurityException ex){throw new CertificateException(ex);}
                }
            };
            SSLContext tls=SSLContext.getInstance("TLS");tls.init(null,new TrustManager[]{trust},null);
            socketFactory=tls.getSocketFactory();endpoint=new URL("https://"+ip+":48721/api");secret=key.substring(0,32);
            selected=null;rows=null;sheets=null;sheet="";book="";row=col=1;offsetX=offsetY=0;notice="";loadSheets();
        }catch(Exception e){toast("Scan the pairing QR shown by BarcodeBridge.exe.");}
    }
    private void loadSheets(){
        notice="Connecting…";
        request(query("sheets"),res->{
            if(res.has("error")){notice=res.optString("error");render();return;}
            book=res.optString("book");sheets=res.optJSONArray("sheets");
            if(sheets==null||sheets.length()==0){notice="No visible worksheets.";render();return;}
            sheet=sheets.optString(0);loadRows();
        });render();
    }
    private void loadRows(){loadRows("");}
    private void loadRows(String prefix){
        selected=null;rows=null;notice=prefix.isEmpty()?"Loading worksheet…":prefix;
        request(cellQuery("preview",sheet,row,col),res->{
            notice=res.has("error")?(prefix+" "+res.optString("error")).trim():prefix;
            rows=res.optJSONArray("rows");maxRow=res.optInt("maxRow",maxRow);maxCol=res.optInt("maxCol",maxCol);render();
        });render();
    }
    private void clearCell(){
        Target t=selected;if(t==null||!t.occupied||busy)return;
        new AlertDialog.Builder(this).setTitle("Clear "+t.label()+"?")
            .setMessage("This removes the contents without shifting cells or changing formatting.")
            .setNegativeButton("Cancel",null).setPositiveButton("Clear",(d,w)->{
                JSONObject q=cellQuery("clear",t.sheet,t.row,t.col);
                try{q.put("token",t.token).put("replace",true);}catch(JSONException ex){return;}
                notice="Clearing "+t.label()+"…";
                request(q,res->{
                    if(res.optBoolean("saved"))loadRows("Cleared "+t.label()+".");
                    else{
                        notice=res.optString("error","Excel did not confirm the clear.");
                        if(notice.equals("Invalid worksheet or cell."))notice="Update the Windows receiver to clear cells.";
                        if(res.optBoolean("conflict")||notice.startsWith("No confirmation"))selected=null;
                        render();
                    }
                });render();
            }).show();
    }
    private void readCellText(boolean above){
        Target t=selected;
        if(busy||t==null||(above&&t.row<2))return;
        request(cellQuery("cellText",t.sheet,above?t.row-1:t.row,t.col),reply->{
            if(reply.has("error")){
                notice=reply.optString("error");
                if(notice.equals("Invalid worksheet or cell."))notice="Update the Windows receiver to use cell copying.";
                render();return;
            }
            render();
            String value=reply.optString("text");
            if(value.isEmpty()){toast(above?"The cell above is empty.":"This cell has no text.");return;}
            if(above){send(value);return;}
            android.content.ClipData clip=android.content.ClipData.newPlainText("Excel cell text",value);
            if(Build.VERSION.SDK_INT>=33){
                android.os.PersistableBundle flags=new android.os.PersistableBundle();
                flags.putBoolean("android.content.extra.IS_SENSITIVE",true);
                clip.getDescription().setExtras(flags);
            }
            ((android.content.ClipboardManager)getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(clip);
            if(Build.VERSION.SDK_INT<33)toast("Copied "+t.label());
        });render();
    }
    private void manual(){
        if(busy||selected==null)return;
        EditText input=new EditText(this);
        input.setSingleLine();
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setHint("Text or barcode number");
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("Enter text for "+selected.label()).setView(input)
          .setNegativeButton("Cancel",null).setPositiveButton("Save",null).create();
        dialog.setOnShowListener(d->dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            String value=input.getText().toString();
            if(value.trim().isEmpty()){input.setError("Enter text or a barcode number");return;}
            if(value.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>2048
                ||value.chars().anyMatch(c->c<32||c==127)){input.setError("Use one line, up to 2,048 bytes");return;}
            dialog.dismiss();send(value);
        }));
        dialog.show();
    }
    private void send(String barcode){
        Target t=selected;if(t==null||busy)return;
        if(barcode.isEmpty()){toast("Barcode is empty");return;}
        if(t.occupied){
            new AlertDialog.Builder(this).setTitle("Replace "+t.label()+"?")
              .setMessage("Current value: "+(t.text.isEmpty()?"Formula or blank-looking value":t.text)+"\n\nNew barcode: "+barcode)
              .setNegativeButton("Cancel",null).setPositiveButton("Replace",(d,w)->write(t,barcode,true)).show();
        }else write(t,barcode,false);
    }
    private void write(Target t,String barcode,boolean replace){
        JSONObject q=cellQuery("write",t.sheet,t.row,t.col);
        try{q.put("token",t.token).put("barcode",barcode).put("replace",replace);}catch(Exception ignored){}
        notice="Saving to "+t.label()+"…";request(q,result->{
            if(result.optBoolean("saved")){toast("Saved to "+t.label());loadRows("Saved to "+t.label()+".");}
            else{notice=result.optString("error","Excel did not confirm the save.");if(result.optBoolean("conflict")||notice.startsWith("No confirmation"))selected=null;render();}
        });render();
    }
    private void assignCell(Target t){
        BatchPlan.Entry<Target> entry=assigning;
        Runnable set=()->{
            if(!batch.assign(entry,t,(a,b)->a.row==b.row&&a.col==b.col&&a.sheet.equalsIgnoreCase(b.sheet))){
                toast("A different barcode already uses "+t.label()+". Choose another cell.");return;
            }
            assigning=null;render();
        };
        if(t.occupied)new AlertDialog.Builder(this).setTitle("Replace "+t.label()+"?")
            .setMessage("Current value: "+(t.text.isEmpty()?"Formula or blank-looking value":t.text)+"\n\nNew barcode: "+entry.code.value)
            .setNegativeButton("Choose another",null).setPositiveButton("Allow replacement",(d,w)->set.run()).show();
        else set.run();
    }
    private void renderBatch(){
        root.addView(label(batch.entries.size()+" code"+(batch.entries.size()==1?"":"s")+" found",20));
        root.addView(label(batchNotice.isEmpty()?"Choose cells for the codes you want. Done saves those codes and skips the rest.":batchNotice,14));
        ScrollView scroll=new ScrollView(this);
        LinearLayout list=new LinearLayout(this);list.setOrientation(1);scroll.addView(list);
        root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        int i=0;
        for(BatchPlan.Entry<Target> e:batch.entries){
            LinearLayout card=new LinearLayout(this);card.setOrientation(1);card.setBackgroundColor(Color.WHITE);
            LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);p.setMargins(0,0,0,dp(8));list.addView(card,p);
            TextView name=label((++i)+". "+e.code.value,17);name.setTextIsSelectable(true);card.addView(name);
            String destination=e.saved?"Saved to "+e.target.label():e.target==null?"Not selected":"Will "+(e.target.occupied?"replace ":"write to ")+e.target.label();
            card.addView(label(e.code.format+" · "+destination,14));
            if(!e.error.isEmpty())card.addView(label(e.error,14));
            if(!e.saved){
                LinearLayout line=line();
                Button choose=button(e.target==null?"Choose cell":"Change cell",()->{if(!busy&&!batchSaving){assigning=e;loadRows();}});
                choose.setEnabled(!busy&&!batchSaving);flex(line,choose);
                if(e.target!=null){
                    Button clear=button("Clear cell",()->{batch.clear(e);render();});
                    clear.setEnabled(!busy&&!batchSaving);flex(line,clear);
                }
                card.addView(line);
            }
        }
        LinearLayout actions=line();
        Button discard=button("Cancel",()->finishBatch());
        Button done=button("Done",()->{
            if(batch.pending()==0){exitBatch();return;}
            batchSaving=true;batchNotice="Saving selected codes…";saveNext();
        });
        discard.setEnabled(!busy&&!batchSaving);
        done.setEnabled(!busy&&!batchSaving);
        flex(actions,discard);flex(actions,done);root.addView(actions);
        root.addView(label(batch.pending()==1?"1 code selected":batch.pending()+" codes selected",13));
    }
    private void exitBatch(){
        batch=null;assigning=null;loadRows();
    }
    private void finishBatch(){
        if(batchSaving||busy)return;
        if(batch.pending()>0)new AlertDialog.Builder(this).setTitle("Discard unsaved assignments?")
            .setMessage("Any codes already saved in Excel will stay there.")
            .setNegativeButton("Keep reviewing",null).setPositiveButton("Discard",(d,w)->exitBatch()).show();
        else exitBatch();
    }
    private void saveNext(){
        BatchPlan.Entry<Target> e=batch.next();
        if(e==null){
            int count=0;for(BatchPlan.Entry<Target> entry:batch.entries)if(entry.saved)count++;
            batchSaving=false;batch=null;assigning=null;
            loadRows(count==1?"Saved 1 barcode.":"Saved "+count+" barcodes.");return;
        }
        Target t=e.target;
        JSONObject q=cellQuery("write",t.sheet,t.row,t.col);
        try{q.put("token",t.token).put("barcode",e.code.value).put("replace",t.occupied);}catch(Exception ignored){}
        request(q,res->{
            if(res.optBoolean("saved")){e.saved=true;saveNext();return;}
            e.target=null;
            e.error=t.label()+": "+res.optString("error","Excel did not confirm the save.");
            batchNotice="Stopped on a save error. Confirmed saves are marked below. Check Excel before reassigning the failed code.";
            batchSaving=false;render();
        });render();
    }
    private void openScanner(boolean pair){openScanner(pair,false);}
    private void openScanner(boolean pair,boolean multi){
        if(busy||(!pair&&!multi&&selected==null))return;
        pairing=pair;batchCamera=multi;captureInProgress=false;
        if(checkSelfPermission(Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED){requestPermissions(new String[]{Manifest.permission.CAMERA},1);return;}
        scanning=true;final int id=++scanId;base();
        root.addView(label(pair?"Point at the PC pairing QR":multi?"Fit all barcodes in the frame, then capture":"Scan to "+selected.label(),17));
        SurfaceView surface=new SurfaceView(this);root.addView(surface,new LinearLayout.LayoutParams(-1,0,1));
        if(multi){
            Button capture=button("Capture barcodes",()->{if(!captureInProgress&&camera!=null){captureInProgress=true;frame(id);}});
            root.addView(capture);
        }
        root.addView(button("Cancel",()->{stopCamera();scanning=false;render();}));
        surface.getHolder().addCallback(new SurfaceHolder.Callback(){
            public void surfaceCreated(SurfaceHolder h){
                if(id!=scanId||!scanning)return;
                try{
                    Camera.CameraInfo info=new Camera.CameraInfo();int index=-1;
                    for(int i=0;i<Camera.getNumberOfCameras();i++){Camera.getCameraInfo(i,info);if(info.facing==Camera.CameraInfo.CAMERA_FACING_BACK){index=i;break;}}
                    if(index<0)throw new IOException();camera=Camera.open(index);
                    previewRotation=info.orientation;camera.setDisplayOrientation(info.orientation);
                    Camera.Parameters p=camera.getParameters();
                    if(p.getSupportedFocusModes().contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE))p.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
                    Camera.Size best=null;
                    for(Camera.Size z:p.getSupportedPreviewSizes())
                        if(best==null||Math.abs(z.width-(multi?1920:1280))<Math.abs(best.width-(multi?1920:1280)))best=z;
                    if(best!=null)p.setPreviewSize(best.width,best.height);
                    camera.setParameters(p);camera.setPreviewDisplay(h);camera.startPreview();if(!multi)frame(id);
                }catch(Exception e){stopCamera();scanning=false;render();toast("The rear camera is not available.");}
            }
            public void surfaceChanged(SurfaceHolder h,int f,int x,int y){}
            public void surfaceDestroyed(SurfaceHolder h){if(id==scanId)stopCamera();}
        });
    }
    private void frame(int id){
        if(camera==null||id!=scanId)return;
        camera.setOneShotPreviewCallback((data,c)->{
            if(id!=scanId)return;
            if(data==null){captureInProgress=false;if(!batchCamera)frame(id);return;}
            Camera.Size size=c.getParameters().getPreviewSize();
            final boolean multi=batchCamera;
            decoder.execute(()->{
                if(multi){
                    List<BatchScan.Code> codes;
                    try{codes=BatchScan.read(data,size.width,size.height);}catch(RuntimeException e){codes=Collections.emptyList();}
                    final List<BatchScan.Code> result=codes;
                    runOnUiThread(()->{
                        if(id!=scanId||!scanning)return;
                        captureInProgress=false;
                        if(result.isEmpty()){toast("No codes found. Move closer or improve the light and try again.");return;}
                        stopCamera();scanning=false;batch=new BatchPlan<>(result);batchNotice="";render();
                    });
                    return;
                }
                String value=decode(data,size.width,size.height);
                if(value==null&&id==scanId){
                    byte[] rotated=new byte[size.width*size.height];
                    for(int y=0;y<size.height;y++)for(int x=0;x<size.width;x++)rotated[x*size.height+size.height-1-y]=data[y*size.width+x];
                    value=decode(rotated,size.height,size.width);
                }
                if(!pairing&&id==scanId){
                    if(value==null){
                        Result skewed=AngleScan.scan(data,size.width,size.height,true,Collections.emptySet(),Collections.emptyList());
                        if(skewed!=null)value=skewed.getText();
                    }
                    if(value!=null){
                        List<BatchScan.Code> codes=BatchScan.read(data,size.width,size.height);
                        if(codes.size()>1){
                            int[] pixels=new int[size.width*size.height];
                            for(int i=0;i<pixels.length;i++){int gray=data[i]&255;pixels[i]=0xff000000|gray*0x010101;}
                            android.graphics.Bitmap snap=android.graphics.Bitmap.createBitmap(pixels,size.width,size.height,android.graphics.Bitmap.Config.ARGB_8888);
                            int rotation=previewRotation;
                            runOnUiThread(()->{if(id==scanId&&scanning){stopCamera();scanning=false;showPicker(snap,codes,rotation);}});
                            return;
                        }
                        if(codes.size()==1)value=codes.get(0).value;
                    }
                }
                final String found=pairing&&!valueOrEmpty(value).startsWith("https://")?null:value;
                runOnUiThread(()->{
                    if(id!=scanId||!scanning)return;
                    if(found==null){frame(id);return;}
                    stopCamera();scanning=false;render();
                    if(pairing)acceptPair(found);else send(found);
                });
            });
        });
    }
    private void showPicker(android.graphics.Bitmap snap,List<BatchScan.Code> codes,int rotation){
        pickingCode=true;base();
        root.addView(label("Choose a barcode for "+selected.label(),20));
        root.addView(label("Tap a highlight or choose a value below.",14));
        SnapshotView picture=new SnapshotView(snap,codes,rotation);
        root.addView(picture,new LinearLayout.LayoutParams(-1,0,2));
        ScrollView scroll=new ScrollView(this);LinearLayout list=new LinearLayout(this);list.setOrientation(1);scroll.addView(list);
        root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        for(int i=0;i<codes.size();i++){
            BatchScan.Code code=codes.get(i);
            Button choose=button((i+1)+". "+code.value+"  ·  "+code.format,()->chooseSnapshotCode(code));
            choose.setGravity(Gravity.CENTER_VERTICAL|Gravity.START);list.addView(choose);
        }
        LinearLayout controls=line();
        flex(controls,button("Cancel",()->{pickingCode=false;render();}));
        flex(controls,button("Rescan",()->{pickingCode=false;openScanner(false);}));
        root.addView(controls);
    }
    private void chooseSnapshotCode(BatchScan.Code code){if(pickingCode){pickingCode=false;render();send(code.value);}}
    private final class SnapshotView extends View {
        final android.graphics.Bitmap snap;
        final List<BatchScan.Code> codes;
        final android.graphics.Matrix map=new android.graphics.Matrix();
        final List<android.graphics.RectF> locations=new ArrayList<>();
        final android.graphics.Paint paint=new android.graphics.Paint(3);
        final int rotation;
        SnapshotView(android.graphics.Bitmap snap,List<BatchScan.Code> codes,int rotation){
            super(MainActivity.this);this.snap=snap;this.codes=codes;this.rotation=rotation;
            setContentDescription("Frozen camera frame with numbered barcode highlights. Choose a value below.");
        }
        @Override protected void onDraw(android.graphics.Canvas canvas){
            canvas.drawColor(0xff182626);
            map.setRotate(rotation);
            android.graphics.RectF photo=new android.graphics.RectF(0,0,snap.getWidth(),snap.getHeight());
            map.mapRect(photo);
            map.postTranslate(-photo.left,-photo.top);
            float scale=Math.min(getWidth()/photo.width(),getHeight()/photo.height());
            map.postScale(scale,scale);
            map.postTranslate((getWidth()-photo.width()*scale)/2,(getHeight()-photo.height()*scale)/2);
            paint.setStyle(android.graphics.Paint.Style.FILL);canvas.drawBitmap(snap,map,paint);
            locations.clear();
            for(int i=0;i<codes.size();i++){
                BatchScan.Code code=codes.get(i);
                if(!code.located()){locations.add(null);continue;}
                float[] pts=new float[code.points.length*2];
                for(int j=0;j<code.points.length;j++){pts[j*2]=code.points[j].getX();pts[j*2+1]=code.points[j].getY();}
                map.mapPoints(pts);
                float l=pts[0],r=l,t=pts[1],b=t;
                for(int j=2;j<pts.length;j+=2){l=Math.min(l,pts[j]);r=Math.max(r,pts[j]);t=Math.min(t,pts[j+1]);b=Math.max(b,pts[j+1]);}
                android.graphics.RectF box=new android.graphics.RectF(l-dp(10),t-dp(10),r+dp(10),b+dp(10));
                locations.add(box);
                paint.setColor(0x3826e1a2);canvas.drawRoundRect(box,dp(5),dp(5),paint);
                paint.setStyle(android.graphics.Paint.Style.STROKE);paint.setColor(0xff36eaa7);paint.setStrokeWidth(dp(2));
                canvas.drawRoundRect(box,dp(5),dp(5),paint);
                paint.setStyle(android.graphics.Paint.Style.FILL);canvas.drawCircle(box.left+dp(9),box.top+dp(9),dp(10),paint);
                paint.setColor(0xff0f2018);paint.setTextSize(dp(12));paint.setTextAlign(android.graphics.Paint.Align.CENTER);
                canvas.drawText(""+(i+1),box.left+dp(9),box.top+dp(13),paint);
            }
        }
        @Override public boolean onTouchEvent(android.view.MotionEvent event){
            if(event.getAction()==android.view.MotionEvent.ACTION_UP){
                int hit=-1;float best=Float.MAX_VALUE;
                for(int i=0;i<locations.size();i++){
                    android.graphics.RectF box=locations.get(i);
                    if(box!=null&&box.contains(event.getX(),event.getY())){
                        float d=(float)Math.hypot(box.centerX()-event.getX(),box.centerY()-event.getY());
                        if(d<best){best=d;hit=i;}
                    }
                }
                if(hit>=0){performClick();chooseSnapshotCode(codes.get(hit));}
            }
            return true;
        }
        @Override public boolean performClick(){super.performClick();return true;}
    }
    private static String valueOrEmpty(String s){return s==null?"":s;}
    private String decode(byte[] b,int w,int h){
        try{
            PlanarYUVLuminanceSource src=new PlanarYUVLuminanceSource(b,w,h,0,0,w,h,false);
            return reader.decodeWithState(new BinaryBitmap(new com.google.zxing.common.HybridBinarizer(src))).getText();
        }catch(Exception e){return null;}finally{reader.reset();}
    }
    private void stopCamera(){scanId++;if(camera!=null){try{camera.setOneShotPreviewCallback(null);camera.stopPreview();}catch(Exception ignored){}camera.release();camera=null;}}
}
