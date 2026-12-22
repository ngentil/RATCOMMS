package app.ratcomms;

public class RxSendTest {
    public static void main(String[] x) {
        RxSend s = new RxSend();
        assert s.barNow() == 0;
        s.start(0, 1311200, 1000);
        s.at(2048);
        assert s.left(3000).isEmpty();                       // too soon to say
        s.at(131120);
        assert s.left(21000).equals(", about 3 min left") : s.left(21000);
        assert s.barNow() == 10 : s.barNow();
        for (int i = 0; i < RxSend.TRIES; i++) assert s.mayRetry();
        assert !s.mayRetry();                                // nothing more got there: say so
        s.start(131120, 1311200, 50000);                     // carrying on: the time counts from here
        s.at(131120);
        assert !s.mayRetry();
        s.at(200000);
        assert s.mayRetry() && s.left(52000).isEmpty();
        s.at(1300000);
        assert s.left(150000).equals(", under a minute left");
        s.at(1311200);
        assert s.barNow() == 100 && s.left(160000).isEmpty();
        System.out.println("RxSendTest ok");
    }
}
