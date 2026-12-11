package app.barcodebridge.local;

import java.util.*;

final class BatchPlan<T> {
    static final class Entry<T> {
        final BatchScan.Code code;
        T target;
        boolean ignored, saved;
        String error="";
        Entry(BatchScan.Code code){this.code=code;}
    }
    final List<Entry<T>> entries=new ArrayList<>();
    BatchPlan(List<BatchScan.Code> codes){for(BatchScan.Code code:codes)entries.add(new Entry<>(code));}
    interface Same<T>{boolean test(T a,T b);}
    boolean assign(Entry<T> entry,T target,Same<T> same){
        if(entry.saved)return false;
        for(Entry<T> other:entries)
            if(other!=entry&&other.target!=null&&same.test(target,other.target))return false;
        entry.target=target;entry.ignored=false;entry.error="";return true;
    }
    void ignore(Entry<T> entry){if(!entry.saved){entry.target=null;entry.ignored=true;entry.error="";}}
    int pending(){int n=0;for(Entry<T> e:entries)if(e.target!=null&&!e.saved)n++;return n;}
    int undecided(){int n=0;for(Entry<T> e:entries)if(e.target==null&&!e.ignored&&!e.saved)n++;return n;}
    Entry<T> next(){for(Entry<T> e:entries)if(e.target!=null&&!e.saved)return e;return null;}
}
