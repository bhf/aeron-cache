package com.bhf.aeroncache.types;

import com.bhf.aeroncache.models.Reusable;
import com.bhf.aeroncache.models.TextValue;

public class ReusableString implements Reusable<String>, TextValue {

    String valueReference;
    final static String EMPTY_STRING = "";

    @Override
    public void clear() {
        valueReference = EMPTY_STRING;
    }

    @Override
    public void copyFrom(String source) {
        valueReference = source;
    }

    @Override
    public void copyFrom(Reusable<String> source) {
        this.copyFrom(source.value());
    }

    public void copyFrom(ReusableString source) {
        valueReference = source.valueReference;
    }

    public void copyFrom(CharSequence source) {
        valueReference = source.toString();
    }

    public void copyFrom(StringBuilder source) {
        valueReference = source.toString();
    }

    @Override
    public String value(){
        return valueReference;
    }

    @Override
    public String asText() {
        return valueReference;
    }

    @Override
    public void fromText(String text) {
        copyFrom(text);
    }

    @Override
    public boolean equals(Object obj) {
        return obj instanceof ReusableString && valueReference.equals(((ReusableString) obj).valueReference) ||
                obj instanceof StringBuilder && valueReference.equals(obj.toString()) ||
                obj instanceof String && valueReference.equals(obj);
    }

    @Override
    public String toString() {
        return valueReference;
    }

    @Override
    public int hashCode() {
        return valueReference.hashCode();
    }

    public void append(char c) {

    }

    public static ReusableString build(String value){
        ReusableString val = new ReusableString();
        val.copyFrom(value);
        return val;
    }
}
