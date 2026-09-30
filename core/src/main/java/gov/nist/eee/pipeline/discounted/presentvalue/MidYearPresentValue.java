package gov.nist.eee.pipeline.discounted.presentvalue;

public class MidYearPresentValue implements PresentValueFormula {
    @Override
    public double presentValue(double value, double rate, double year) {
        if(year == 0)
            return value;

        return value * Math.pow(1.0 / (1.0 + rate), year - 0.5);
    }
}
