package org.openstreetmap.josm.plugins.wayheatmaptracer.service.tracing.probabilistic;
import java.util.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
/** Owned sealed FINAL original relation; cursor and V1 digest share one immutable word inventory. */
final class PackedFinalAdmission {
    static final String VERSION="FINAL_ORIGINAL_PAIR_BITS_V1";
    interface Edge {int row();int from();int to();boolean authorized();}
    @FunctionalInterface interface Visitor {void accept(int row,int from,int to);}
    private static final byte[] TAG=VERSION.getBytes(StandardCharsets.US_ASCII);
    private static final long SLOT_CAP=8_000_000;
    static final class Progress {long validatedTuples,addressedBits,writtenBits,initializedBytes,initializedWords,encodedBytes,cursorWords,cursorTuples,cursorRowAdvances,headerBytes,hashedBytes;boolean started;
        @Override public String toString(){return "encoding="+VERSION+"\nvalidatedTuples="+validatedTuples+"\naddressedBits="+addressedBits+"\nwrittenBits="+writtenBits+"\ninitializedPayloadBytes="+initializedBytes+"\ninitializedPayloadWords="+initializedWords+"\nencodedPayloadBytes="+encodedBytes+"\ncursorWordsRead="+cursorWords+"\ncursorTuplesEmitted="+cursorTuples+"\ncursorRowAdvances="+cursorRowAdvances+"\nconstructedHeaderBytes="+headerBytes+"\nhashedBytes="+hashedBytes+"\n";}}
    private final int[] widths;private final long[] offsets,words;private final int slots;private final byte[] header;private final int payloadLength;private final SourceContinuitySnapshot.Budget budget;private final Progress progress;private String fingerprint;private Binding binding;
    /** Producer-bound identity handle; neither a new pair subset nor a caller-supplied cursor. */
    static final class Binding {
        private final PackedFinalAdmission relation;
        private final SourceContinuitySnapshot.BoundReceipt source;
        private final InferenceProfile[] profiles;
        private final EvidenceModelParameters parameters;
        private final org.openstreetmap.josm.plugins.wayheatmaptracer.model.MetricRegion region;
        private final String model;
        private Binding(PackedFinalAdmission relation,SourceContinuitySnapshot.BoundReceipt source,InferenceProfile[] profiles,EvidenceModelParameters parameters,String model){this.relation=relation;this.source=source;this.profiles=profiles;this.parameters=parameters;this.model=model;region=source.source().evidence().decisionRegion();}
        PackedFinalAdmission require(SourceContinuitySnapshot.Budget budget,SourceContinuitySnapshot.BoundReceipt requested,List<InferenceProfile> rows,EvidenceModelParameters params,org.openstreetmap.josm.plugins.wayheatmaptracer.model.MetricRegion requestedRegion,String requestedModel){
            relation.open();source.rows();if(budget!=relation.budget||source!=requested||parameters!=params||region!=requestedRegion||model!=requestedModel||profiles.length!=rows.size())throw new IllegalArgumentException("Foreign final relation source/domain/model/parameters/region/owner");
            for(int r=0;r<profiles.length;r++){budget.step();if(rows.get(r)!=profiles[r])throw new IllegalArgumentException("Foreign evaluated original row");}return relation;
        }
    }
    Binding bind(SourceContinuitySnapshot.BoundReceipt source,List<InferenceProfile> profiles,EvidenceModelParameters parameters,String model){
        open();Objects.requireNonNull(source);Objects.requireNonNull(parameters);Objects.requireNonNull(model);source.rows();
        if(binding!=null){binding.require(budget,source,profiles,parameters,source.source().evidence().decisionRegion(),model);return binding;}
        requireBinding(budget,profiles);InferenceProfile[] copy=budget.own(32L+8L*profiles.size(),()->new InferenceProfile[profiles.size()]);for(int r=0;r<copy.length;r++){budget.step();copy[r]=profiles.get(r);}Binding result=budget.own(96L,()->new Binding(this,source,copy,parameters,model));binding=result;return result;
    }
    private PackedFinalAdmission(int[] widths,long[] offsets,long[] words,int slots,byte[] header,int payloadLength,SourceContinuitySnapshot.Budget budget,Progress progress){this.widths=widths;this.offsets=offsets;this.words=words;this.slots=slots;this.header=header;this.payloadLength=payloadLength;this.budget=budget;this.progress=progress;}
    static PackedFinalAdmission build(int[] input,Collection<? extends Edge> edges,SourceContinuitySnapshot.Budget budget,Progress progress){
        alive(budget);budget.step();if(progress.started)throw new IllegalArgumentException("Progress cannot be reset/reused");progress.started=true;if(input==null||input.length<2||edges==null)throw new IllegalArgumentException("Original row widths required");long total=0,encodedBytes=0;
        for(int r=0;r<input.length;r++){budget.step();if(input[r]<=0)throw new IllegalArgumentException("Nonpositive original width");if(r>0){budget.step();long product=Math.multiplyExact((long)input[r-1],input[r]);total=Math.addExact(total,product);encodedBytes=Math.addExact(encodedBytes,(product+7)/8);if(total>SLOT_CAP)throw new IllegalArgumentException("Original slot cap exceeded");}}
        int count=Math.toIntExact(total),bytes=Math.toIntExact(encodedBytes),wordCount=Math.toIntExact((encodedBytes+7)/8),headerSize=Math.toIntExact(TAG.length+4L*(input.length+1));budget.step();budget.owner.reserve(544L+12L*input.length+headerSize+8L*wordCount);int[] widths=new int[input.length];long[] offsets=new long[input.length-1];long start=0;
        for(int r=0;r<input.length;r++){budget.step();widths[r]=input[r];if(r+1<input.length){budget.step();offsets[r]=start;start+=8*((Math.multiplyExact((long)input[r],input[r+1])+7)/8);}}
        byte[] header=new byte[headerSize];long[] words=new long[wordCount];int position=0;for(byte b:TAG){budget.step();header[position++]=b;progress.headerBytes++;}position=integer(header,position,widths.length,budget,progress);for(int w:widths)position=integer(header,position,w,budget,progress);
        for(int i=0;i<words.length;i++){budget.step();words[i]=0;progress.initializedWords++;}
        for(var p:edges){budget.step();if(p==null||!p.authorized()||p.row()<0||p.row()>=widths.length-1||p.from()<0||p.from()>=widths[p.row()]||p.to()<0||p.to()>=widths[p.row()+1])throw new IllegalArgumentException("Foreign final original edge");progress.validatedTuples++;budget.step();long slot=offsets[p.row()]+(long)p.from()*widths[p.row()+1]+p.to();int address=(int)(slot>>>6);long mask=1L<<((int)slot&63);progress.addressedBits++;budget.step();if((words[address]&mask)!=0)throw new IllegalArgumentException("Duplicate final edge");words[address]|=mask;progress.writtenBits++;}
        alive(budget);budget.step();return new PackedFinalAdmission(widths,offsets,words,count,header,bytes,budget,progress);
    }
    private static int integer(byte[] target,int at,int value,SourceContinuitySnapshot.Budget budget,Progress progress){for(int shift=24;shift>=0;shift-=8){budget.step();target[at++]=(byte)(value>>>shift);progress.headerBytes++;}return at;}
    private static void alive(SourceContinuitySnapshot.Budget budget){budget.cancellation.checkpoint();if(budget.owner.isClosed())throw new IllegalStateException("Closed encoding owner");}
    private void open(){alive(budget);budget.step();}
    boolean allowed(int row,int from,int to){open();if(row<0||row>=widths.length-1||from<0||from>=widths[row]||to<0||to>=widths[row+1])throw new IllegalArgumentException("Outside original row widths");long slot=offsets[row]+(long)from*widths[row+1]+to;return (words[(int)(slot>>>6)]&(1L<<((int)slot&63)))!=0;}
    String digest(){open();if(fingerprint==null)try{budget.owner.reserve(512);var hash=MessageDigest.getInstance("SHA-256");for(byte b:header){budget.step();hash.update(b);progress.hashedBytes++;}for(int i=0;i<payloadLength;i++){budget.step();byte b=(byte)(words[i>>>3]>>>((i&7)*8));progress.encodedBytes++;hash.update(b);progress.hashedBytes++;}alive(budget);fingerprint=HexFormat.of().formatHex(hash.digest());}catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}return fingerprint;}
    /** Binding checks use the same shared budget and immutable original widths; no substitute subset is accepted. */
    void requireBinding(SourceContinuitySnapshot.Budget expected,List<InferenceProfile> profiles){open();if(expected!=budget||profiles.size()!=widths.length)throw new IllegalArgumentException("Foreign packed relation budget/domain");for(int r=0;r<widths.length;r++){budget.step();if(profiles.get(r).cells().size()!=widths[r])throw new IllegalArgumentException("Foreign original row width");}digest();}
    /** Enumerates every sealed true bit in original order; words, tuples and row advances are charged. */
    void forEach(Visitor visitor){open();Objects.requireNonNull(visitor);int row=0;for(int i=0;i<words.length;i++){alive(budget);budget.step();progress.cursorWords++;long word=words[i];while(word!=0){alive(budget);budget.step();long bit=64L*i+Long.numberOfTrailingZeros(word);while(row+1<offsets.length&&bit>=offsets[row+1]){budget.step();progress.cursorRowAdvances++;row++;}long local=bit-offsets[row];if(local<0||local>=(long)widths[row]*widths[row+1])throw new IllegalStateException("Corrupt sealed relation padding");progress.cursorTuples++;visitor.accept(row,(int)(local/widths[row+1]),(int)(local%widths[row+1]));word&=word-1;}}open();}
    int storageWords(){open();return words.length;}
    int slots(){open();return slots;}
    int payloadBytes(){open();return payloadLength;}
    String work(){return progress.toString();}
}
